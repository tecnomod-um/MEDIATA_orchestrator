package org.taniwha.tools.state;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mongodb.WriteConcern;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Updates;
import org.bson.Document;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Repository;
import org.taniwha.tools.ToolError;
import org.taniwha.tools.ToolException;

import java.time.Instant;
import java.util.Date;

@Repository
public class MongoToolInvocationStore implements ToolInvocationStore {
    public static final String COLLECTION = "tool_invocations";
    private final MongoCollection<Document> collection;
    private final ObjectMapper json;

    public MongoToolInvocationStore(MongoTemplate mongo, ObjectMapper json) {
        collection = mongo.getCollection(COLLECTION).withWriteConcern(WriteConcern.MAJORITY);
        this.json = json;
    }

    @Override
    public Claim claim(String caller, String operation, String invocationId, String fingerprint) {
        String key = StateDocuments.key(caller, operation, invocationId);
        Instant now = Instant.now();
        Document document = new Document("_id", key).append("caller", caller).append("operation", operation)
                .append("fingerprint", fingerprint).append("state", State.RUNNING.name())
                .append("startedAt", Date.from(now)).append("expiresAt", Date.from(now.plusSeconds(86400)));
        try {
            collection.insertOne(document);
            return new Claim(true, decode(document));
        } catch (com.mongodb.MongoWriteException duplicate) {
            if (duplicate.getError().getCode() != 11000) throw duplicate;
            Document existing = collection.find(Filters.eq("_id", key)).first();
            if (existing == null) throw StateDocuments.unavailable();
            return new Claim(false, decode(existing));
        }
    }

    @Override
    public void complete(String key, String resultJson) {
        StateDocuments.checkResultSize(resultJson);
        if (collection.updateOne(Filters.and(Filters.eq("_id", key), Filters.eq("state", State.RUNNING.name())),
                Updates.combine(Updates.set("state", State.SUCCEEDED.name()), Updates.set("resultJson", resultJson)))
                .getModifiedCount() != 1) throw StateDocuments.unknown();
    }

    @Override
    public void fail(String key, ToolError error) {
        Document value = new Document("code", error.code().name()).append("message", error.message())
                .append("retry", error.retry().name()).append("outcome", error.outcome().name()).append("diagnosticId", error.diagnosticId());
        collection.updateOne(Filters.and(Filters.eq("_id", key), Filters.eq("state", State.RUNNING.name())),
                Updates.combine(Updates.set("state", error.outcome() == ToolError.Outcome.UNKNOWN ? State.UNKNOWN.name() : State.FAILED.name()),
                        Updates.set("error", value)));
    }

    private Entry decode(Document document) {
        Document failure = document.get("error", Document.class);
        ToolError error = failure == null ? null : json.convertValue(failure, ToolError.class);
        return new Entry(document.getString("_id"), document.getString("fingerprint"), State.valueOf(document.getString("state")),
                document.getString("resultJson"), error, document.getDate("startedAt").toInstant());
    }
}
