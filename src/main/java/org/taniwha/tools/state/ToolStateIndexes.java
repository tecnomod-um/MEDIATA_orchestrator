package org.taniwha.tools.state;

import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Component;
import java.util.concurrent.TimeUnit;

@Component
public class ToolStateIndexes implements ApplicationRunner {
    private final MongoTemplate mongo;
    public ToolStateIndexes(MongoTemplate mongo) { this.mongo = mongo; }
    public void run(ApplicationArguments arguments) {
        for (String collection : java.util.List.of(MongoToolInvocationStore.COLLECTION, MongoToolJobStore.COLLECTION)) {
            mongo.getCollection(collection).createIndex(Indexes.ascending("expiresAt"),
                    new IndexOptions().name("tool_state_expiry").expireAfter(0L, TimeUnit.SECONDS));
        }
    }
}
