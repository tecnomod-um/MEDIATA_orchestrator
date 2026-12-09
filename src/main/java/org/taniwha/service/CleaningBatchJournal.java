package org.taniwha.service;

import com.mongodb.WriteConcern;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.*;
import org.springframework.data.mongodb.core.query.*;
import org.springframework.stereotype.Component;
import org.taniwha.model.CleaningBatch;
import java.time.*;
import java.util.*;

@Component
public class CleaningBatchJournal {
    private final MongoTemplate store;
    public CleaningBatchJournal(MongoTemplate template) {
        store=new MongoTemplate(template.getMongoDatabaseFactory(),template.getConverter());
        store.setWriteConcern(WriteConcern.MAJORITY.withJournal(true));
    }
    public CleaningBatch find(String id) { return store.findById(id,CleaningBatch.class); }
    public void insert(CleaningBatch batch) { store.insert(batch); }
    public long pendingCount() { return store.count(Query.query(Criteria.where("state").nin("COMMITTED","ROLLED_BACK")),CleaningBatch.class); }
    public List<CleaningBatch> claimReady(int limit) {
        var candidates=store.find(Query.query(Criteria.where("state").nin("COMMITTED","ROLLED_BACK").and("leaseUntil").lt(Instant.now()))
                .with(Sort.by("createdAt")).limit(limit),CleaningBatch.class);
        var claimed=new ArrayList<CleaningBatch>();
        for(var candidate:candidates) {
            var batch=store.findAndModify(Query.query(Criteria.where("_id").is(candidate.getId()).and("leaseUntil").lt(Instant.now())),
                    new Update().set("leaseOwner",UUID.randomUUID().toString()).set("leaseUntil",Instant.now().plus(Duration.ofMinutes(12))),
                    FindAndModifyOptions.options().returnNew(true),CleaningBatch.class);
            if(batch!=null) claimed.add(batch);
        }
        return claimed;
    }
    public void saveOwned(CleaningBatch batch) {
        CleaningBatch saved=store.findAndReplace(Query.query(Criteria.where("_id").is(batch.getId()).and("leaseOwner").is(batch.getLeaseOwner())
                        .and("leaseUntil").gt(Instant.now())),batch,FindAndReplaceOptions.options().returnNew());
        if(saved==null) throw new IllegalStateException("Cleaning coordinator lease was lost.");
    }
}
