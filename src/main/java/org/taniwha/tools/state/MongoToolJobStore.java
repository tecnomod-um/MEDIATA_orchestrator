package org.taniwha.tools.state;

import com.mongodb.WriteConcern;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Updates;
import org.bson.Document;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Repository;
import org.taniwha.tools.dto.NodeToolContracts.JobKind;
import java.time.Instant;
import java.util.Date;

@Repository
public class MongoToolJobStore implements ToolJobStore {
    public static final String COLLECTION = "tool_jobs";
    private final MongoCollection<Document> collection;

    public MongoToolJobStore(MongoTemplate mongo) {
        collection = mongo.getCollection(COLLECTION).withWriteConcern(WriteConcern.MAJORITY);
    }

    public void remember(String caller, String nodeId, JobKind kind, String jobId) {
        Instant now = Instant.now();
        collection.insertOne(new Document("_id", key(caller, nodeId, kind, jobId)).append("caller", caller)
                .append("nodeId", nodeId).append("kind", kind.name()).append("jobId", jobId)
                .append("resultState", ResultState.NONE.name()).append("createdAt", Date.from(now))
                .append("expiresAt", Date.from(now.plusSeconds(86400))));
    }

    public Job find(String caller, String nodeId, JobKind kind, String jobId) {
        Document found = collection.find(Filters.and(Filters.eq("_id", key(caller, nodeId, kind, jobId)),
                Filters.gt("expiresAt", new Date()))).first();
        if (found == null) return null;
        Date since = found.getDate("fetchingSince");
        return new Job(caller, nodeId, kind, jobId, ResultState.valueOf(found.getString("resultState")),
                found.getString("resultJson"), since == null ? null : since.toInstant());
    }

    public boolean claimResult(Job job) {
        return collection.updateOne(Filters.and(Filters.eq("_id", key(job)), Filters.eq("resultState", ResultState.NONE.name())),
                Updates.combine(Updates.set("resultState", ResultState.FETCHING.name()), Updates.set("fetchingSince", new Date())))
                .getModifiedCount() == 1;
    }

    public void completeResult(Job job, String resultJson) {
        StateDocuments.checkResultSize(resultJson);
        if (collection.updateOne(Filters.and(Filters.eq("_id", key(job)), Filters.eq("resultState", ResultState.FETCHING.name())),
                Updates.combine(Updates.set("resultState", ResultState.COMPLETE.name()), Updates.set("resultJson", resultJson)))
                .getModifiedCount() != 1) throw StateDocuments.unknown();
    }

    public void uncertainResult(Job job) {
        collection.updateOne(Filters.and(Filters.eq("_id", key(job)), Filters.eq("resultState", ResultState.FETCHING.name())),
                Updates.set("resultState", ResultState.UNKNOWN.name()));
    }

    private static String key(Job job) { return key(job.caller(), job.nodeId(), job.kind(), job.jobId()); }
    private static String key(String caller, String node, JobKind kind, String id) {
        return StateDocuments.key(caller, node, kind.name(), id);
    }
}
