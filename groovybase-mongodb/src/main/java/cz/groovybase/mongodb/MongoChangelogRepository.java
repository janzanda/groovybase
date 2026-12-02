package cz.groovybase.mongodb;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.bson.Document;
import org.bson.conversions.Bson;

import com.mongodb.ReadPreference;
import com.mongodb.WriteConcern;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.UpdateOptions;
import com.mongodb.client.model.Updates;

import cz.groovybase.changelog.ChangelogEntry;
import cz.groovybase.changelog.ChangelogRepository;
import cz.groovybase.changelog.ExecutionStatus;
import cz.groovybase.script.ScriptType;

/**
 * Changelog stored in one MongoDB collection, one document per script. The identity of the script is
 * the {@code _id} of its document; the other fields carry the same information as the columns of the
 * JDBC changelog.
 *
 * <p>The record of a script is written after the script has finished and is never part of a
 * transaction of the application. It is written with write concern {@code majority} and read from
 * the primary, so that an instance that takes over after a failover sees what the previous one did.
 */
public class MongoChangelogRepository implements ChangelogRepository {

    /** Default collection name. */
    public static final String DEFAULT_COLLECTION = "GB_CHANGELOG";

    private final MongoCollection<Document> collection;

    public MongoChangelogRepository(MongoDatabase database, String collection) {
        this.collection = database.getCollection(MongoNames.requireValidCollection(collection))
                .withWriteConcern(WriteConcern.MAJORITY).withReadPreference(ReadPreference.primary());
    }

    /** MongoDB creates a collection when the first document is written; there is nothing to prepare. */
    @Override
    public void ensureTable() {
    }

    @Override
    public boolean joinsScriptTransaction() {
        return false;
    }

    @Override
    public Map<String, ChangelogEntry> findAll() {
        Map<String, ChangelogEntry> entries = new LinkedHashMap<>();
        for (Document document : this.collection.find()) {
            ChangelogEntry entry = new ChangelogEntry(document.getString("_id"),
                    ScriptType.valueOf(document.getString("scriptType")), document.getString("description"),
                    document.getString("fileName"), document.getString("checksum"),
                    ExecutionStatus.valueOf(document.getString("status")), document.getDate("executedAt").toInstant(),
                    ((Number) document.get("durationMs")).longValue(), document.getString("errorMessage"),
                    document.getString("executedBy"), ((Number) document.get("execCount")).intValue());
            entries.put(entry.scriptId(), entry);
        }
        return entries;
    }

    /** Same as {@link #recordInNewTransaction}: this changelog never takes part in a transaction. */
    @Override
    public void record(ChangelogEntry entry) {
        recordInNewTransaction(entry);
    }

    @Override
    public void recordInNewTransaction(ChangelogEntry entry) {
        List<Bson> changes = new ArrayList<>();
        changes.add(Updates.set("scriptType", entry.type().name()));
        changes.add(Updates.set("description", entry.description()));
        changes.add(Updates.set("fileName", entry.fileName()));
        changes.add(Updates.set("checksum", entry.checksum()));
        changes.add(Updates.set("status", entry.status().name()));
        changes.add(Updates.set("executedAt", Date.from(entry.executedAt())));
        changes.add(Updates.set("durationMs", entry.durationMs()));
        changes.add(Updates.set("errorMessage", entry.errorMessage()));
        changes.add(Updates.set("executedBy", entry.executedBy()));
        changes.add(Updates.inc("execCount", 1));
        this.collection.updateOne(Filters.eq("_id", entry.scriptId()), Updates.combine(changes),
                new UpdateOptions().upsert(true));
    }

    @Override
    public void delete(Collection<String> scriptIds) {
        if (!scriptIds.isEmpty()) {
            this.collection.deleteMany(Filters.in("_id", scriptIds));
        }
    }
}
