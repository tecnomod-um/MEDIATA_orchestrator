package org.taniwha.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.taniwha.dto.CleaningBatchDTO.*;
import org.taniwha.model.CleaningBatch;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;

/** Durable commit/abort decisions. A lost reply is unresolved work, never reported as a successful rollback. */
@Service
public class CleaningBatchService {
    private static final org.slf4j.Logger logger=org.slf4j.LoggerFactory.getLogger(CleaningBatchService.class);
    private final CleaningBatchJournal store;
    private final NodeAccessService access;
    private final NodeService nodes;
    private final CleaningParticipantClient participants;
    private final ObjectMapper json;
    private final java.util.concurrent.ThreadPoolExecutor workers = new java.util.concurrent.ThreadPoolExecutor(2,2,0,
            java.util.concurrent.TimeUnit.MILLISECONDS,new java.util.concurrent.SynchronousQueue<>(), task -> {
                Thread thread=new Thread(task,"cleaning-coordinator"); thread.setDaemon(true); return thread;
            });

    @jakarta.annotation.PreDestroy public void shutdown() { workers.shutdownNow(); }

    public CleaningBatchService(CleaningBatchJournal store, NodeAccessService access, NodeService nodes,
                                CleaningParticipantClient participants, ObjectMapper json) {
        this.store=store;
        this.access=access; this.nodes=nodes; this.participants=participants; this.json=json;
    }

    public View start(Authentication caller,String userToken,Start request) throws Exception {
        if(caller==null || !caller.isAuthenticated()) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        if(request==null || request.files()==null || request.files().isEmpty() || request.files().size()>100)
            throw new IllegalArgumentException("Select between 1 and 100 files for cleaning.");
        if(request.requestId()==null) throw new IllegalArgumentException("Cleaning request ID is required.");
        String id=UUID.fromString(request.requestId()).toString();
        if(json.writeValueAsBytes(request).length>1024*1024) throw new IllegalArgumentException("Cleaning request exceeds 1 MB.");
        var grouped=new TreeMap<String,List<CleaningBatch.FilePlan>>(); var names=new HashSet<String>();
        for(var file:request.files()) {
            if(file==null || file.nodeId()==null || !file.nodeId().matches("[A-Za-z0-9_-]{1,128}") || file.name()==null
                    || !file.name().matches("[^/\\\\]{1,250}") || file.sourceVersion()==null || !file.sourceVersion().matches("[0-9a-f]{64}")
                    || file.options()==null || !file.options().isObject() || !names.add(file.nodeId()+"\u0000"+file.name()))
                throw new IllegalArgumentException("Invalid cleaning file or source version.");
            if(!access.checkUserAccess(file.nodeId(),userToken)) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
            grouped.computeIfAbsent(file.nodeId(),ignored->new ArrayList<>()).add(new CleaningBatch.FilePlan(file.name(),file.sourceVersion(),json.writeValueAsString(file.options())));
        }
        if(grouped.size()>16) throw new IllegalArgumentException("At most 16 cleaning participants are supported per batch.");
        String hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(request)));
        CleaningBatch existing=store.find(id);
        if(existing!=null) return replay(caller,existing,hash);
        if(store.pendingCount()>=128)
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Cleaning coordinator is busy.");
        var batch=new CleaningBatch(); batch.setId(id); batch.setOwner(caller.getName()); batch.setRequestHash(hash);
        batch.setCreatedAt(Instant.now()); batch.setUpdatedAt(Instant.now()); batch.setState("PREPARING");
        var plans=new ArrayList<CleaningBatch.Participant>();
        for(var entry:grouped.entrySet()) {
            var node=nodes.findNodeById(entry.getKey());
            if(node==null) throw new IllegalArgumentException("Unknown cleaning participant.");
            plans.add(new CleaningBatch.Participant(node.getNodeId(),node.getServiceUrl(),"NEW",List.copyOf(entry.getValue())));
        }
        batch.setParticipants(plans);
        try { store.insert(batch); }
        catch(DuplicateKeyException raced) { return replay(caller,store.find(id),hash); }
        return view(batch);
    }

    public View status(Authentication caller,String id) {
        if(caller==null || !caller.isAuthenticated()) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        CleaningBatch batch=store.find(UUID.fromString(id).toString());
        if(batch==null || !batch.getOwner().equals(caller.getName())) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return view(batch);
    }

    @Scheduled(fixedDelayString="${cleaning.coordinator.poll-ms:1000}")
    public void recover() {
        try {
            int capacity=2-workers.getActiveCount();
            if(capacity<=0) return;
            for(CleaningBatch batch:store.claimReady(capacity)) workers.execute(()->advance(batch));
        } catch(RuntimeException unavailable) { logger.warn("Cleaning recovery is waiting for its durable journal: {}", unavailable.getClass().getSimpleName()); }
    }

    void advance(CleaningBatch batch) {
        try {
            if(batch.getState().equals("PREPARING")) {
                for(int index=0;index<batch.getParticipants().size();index++) {
                    if(!batch.getParticipants().get(index).state().equals("NEW")) continue;
                    require(participants.phase(renew(batch),batch.getParticipants().get(index),"prepare"),"PREPARED");
                    participant(batch,index,"PREPARED"); persist(batch);
                }
                batch.setState("APPLYING"); persist(batch);
            }
            if(batch.getState().equals("APPLYING")) {
                for(int index=0;index<batch.getParticipants().size();index++) {
                    if(batch.getParticipants().get(index).state().equals("APPLIED")) continue;
                    require(participants.phase(renew(batch),batch.getParticipants().get(index),"apply"),"APPLIED");
                    participant(batch,index,"APPLIED"); persist(batch);
                }
                batch.setState("COMMIT_DECIDED"); persist(batch);
            }
        } catch(Exception failure) {
            logger.warn("Cleaning batch {} stopped before publication in phase {}: {}",batch.getId(),batch.getState(),failure.getClass().getSimpleName());
            if(batch.getState().equals("COMMIT_DECIDED")) return;
            try { batch.setState("ABORT_DECIDED"); persist(batch); }
            catch(RuntimeException lostStoreOrLease) { return; }
        }
        try {
            if(batch.getState().equals("COMMIT_DECIDED")) {
                for(int index=0;index<batch.getParticipants().size();index++) {
                    if(batch.getParticipants().get(index).state().equals("COMMITTED")) continue;
                    require(participants.phase(renew(batch),batch.getParticipants().get(index),"commit"),"COMMITTED");
                    participant(batch,index,"COMMITTED"); persist(batch);
                }
                batch.setState("COMMITTED"); persist(batch);
            } else if(batch.getState().equals("ABORT_DECIDED")) {
                for(int index=0;index<batch.getParticipants().size();index++) {
                    if(batch.getParticipants().get(index).state().equals("ABORTED")) continue;
                    require(participants.phase(renew(batch),batch.getParticipants().get(index),"abort"),"ABORTED");
                    participant(batch,index,"ABORTED"); persist(batch);
                }
                batch.setState("ROLLED_BACK"); persist(batch);
            }
        } catch(Exception unavailableParticipant) { logger.warn("Cleaning batch {} remains in {} awaiting participant reconciliation",batch.getId(),batch.getState()); }
        finally {
            try {
                if(Set.of("COMMITTED","ROLLED_BACK").contains(batch.getState())) {
                    batch.setRecoveryFailures(0); batch.setLeaseUntil(Instant.EPOCH);
                } else {
                    int failures=Math.min(6,batch.getRecoveryFailures()+1);
                    batch.setRecoveryFailures(failures);
                    batch.setLeaseUntil(Instant.now().plusSeconds(Math.min(60,1L<<failures)));
                }
                persist(batch);
            } catch(RuntimeException lostLease) { logger.debug("Cleaning recovery lease is no longer owned for batch {}",batch.getId()); }
        }
    }

    private CleaningBatch renew(CleaningBatch batch) { batch.setLeaseUntil(Instant.now().plus(Duration.ofMinutes(12))); persist(batch); return batch; }
    private void persist(CleaningBatch batch) {
        batch.setUpdatedAt(Instant.now());
        store.saveOwned(batch);
    }
    private void participant(CleaningBatch batch,int index,String state) {
        var list=new ArrayList<>(batch.getParticipants()); var previous=list.get(index);
        list.set(index,new CleaningBatch.Participant(previous.nodeId(),previous.origin(),state,previous.files())); batch.setParticipants(list);
    }
    private void require(String actual,String expected) { if(!expected.equals(actual)) throw new IllegalStateException("Participant has not acknowledged the requested phase."); }
    private View replay(Authentication caller,CleaningBatch batch,String hash) {
        if(batch==null || !batch.getOwner().equals(caller.getName()) || !batch.getRequestHash().equals(hash))
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Cleaning request ID was already used.");
        return view(batch);
    }
    private View view(CleaningBatch batch) {
        int completed=(int)batch.getParticipants().stream().filter(participant->Set.of("COMMITTED","ABORTED").contains(participant.state())).count();
        String message=switch(batch.getState()) {
            case "COMMITTED" -> "Cleaning completed for the complete selection.";
            case "ROLLED_BACK" -> "Cleaning could not complete. All participants acknowledged rollback.";
            case "ABORT_DECIDED" -> "Cleaning is being rolled back. Some participants are still being reconciled.";
            case "COMMIT_DECIDED" -> "Commit is durable. Waiting for all participants to publish the prepared result.";
            default -> "Preparing the complete cleaning selection.";
        };
        return new View(batch.getId(),batch.getState(),completed,batch.getParticipants().size(),message);
    }
}
