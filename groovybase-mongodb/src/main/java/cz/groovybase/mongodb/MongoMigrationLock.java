package cz.groovybase.mongodb;

import java.time.Duration;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import org.bson.Document;
import org.bson.conversions.Bson;

import com.mongodb.ErrorCategory;
import com.mongodb.MongoWriteException;
import com.mongodb.ReadPreference;
import com.mongodb.WriteConcern;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.FindOneAndUpdateOptions;
import com.mongodb.client.model.ReturnDocument;
import com.mongodb.client.model.UpdateOptions;
import com.mongodb.client.model.Updates;

import cz.groovybase.lock.HeartbeatMigrationLock;

/**
 * Lock kept in a single MongoDB document.
 *
 * <p>The document stores the owner and an expiration time. Taking the lock is one
 * {@code findOneAndUpdate} whose filter matches only a free or expired document, so MongoDB decides
 * atomically who gets it. Expiration is computed from the clock of the MongoDB server ({@code $$NOW}
 * in an update pipeline), not from the clocks of the instances.
 */
public class MongoMigrationLock extends HeartbeatMigrationLock {

    /** Default collection name. */
    public static final String DEFAULT_COLLECTION = "GB_LOCK";

    private static final int ID = 1;

    private final MongoCollection<Document> collection;

    private final AtomicBoolean documentEnsured = new AtomicBoolean();

    /**
     * Creates a lock renewed three times per time-to-live and polled once per second while waiting.
     */
    public MongoMigrationLock(MongoDatabase database, String collection, String owner, Duration ttl) {
        this(database, collection, owner, ttl, defaultHeartbeatInterval(ttl), defaultPollInterval(ttl));
    }

    public MongoMigrationLock(MongoDatabase database, String collection, String owner, Duration ttl,
            Duration heartbeatInterval, Duration pollInterval) {
        super(MongoNames.requireValidCollection(collection), owner, ttl, heartbeatInterval, pollInterval);
        this.collection = database.getCollection(collection).withWriteConcern(WriteConcern.MAJORITY)
                .withReadPreference(ReadPreference.primary());
    }

    @Override
    protected void prepare() {
        ensureDocument();
    }

    /** Creates the lock document if it does not exist yet. */
    public void ensureDocument() {
        if (this.documentEnsured.get()) {
            return;
        }
        try {
            this.collection.updateOne(Filters.eq("_id", ID), Updates.setOnInsert("lockedBy", null),
                    new UpdateOptions().upsert(true));
        }
        catch (MongoWriteException ex) {
            // Two instances inserting the document at the same moment: the other one was faster.
            if (ex.getError().getCategory() != ErrorCategory.DUPLICATE_KEY) {
                throw ex;
            }
        }
        this.documentEnsured.set(true);
    }

    @Override
    protected Attempt tryAcquire() {
        Bson freeOrExpired = Filters.and(Filters.eq("_id", ID), Filters.expr(new Document("$or", Arrays.asList(
                new Document("$eq", Arrays.asList(new Document("$ifNull", Arrays.asList("$lockedBy", null)), null)),
                new Document("$lt", Arrays.asList("$expiresAt", "$$NOW"))))));
        List<Bson> take = List.of(new Document("$set", new Document("lockedBy", owner()).append("lockedAt", "$$NOW")
                .append("expiresAt", new Document("$add", Arrays.asList("$$NOW", ttl().toMillis())))));
        Document before = this.collection.findOneAndUpdate(freeOrExpired, take,
                new FindOneAndUpdateOptions().returnDocument(ReturnDocument.BEFORE));
        if (before != null) {
            return new Attempt(true, before.getString("lockedBy"), null);
        }
        Document holder = this.collection.find(Filters.eq("_id", ID)).first();
        String lockedBy = holder != null ? holder.getString("lockedBy") : null;
        Date lockedAt = holder != null ? holder.getDate("lockedAt") : null;
        return new Attempt(false, lockedBy != null ? lockedBy : "another instance",
                lockedAt != null ? lockedAt.toInstant() : null);
    }

    @Override
    protected boolean renew() {
        List<Bson> extend = List.of(new Document("$set",
                new Document("expiresAt", new Document("$add", Arrays.asList("$$NOW", ttl().toMillis())))));
        return this.collection.updateOne(Filters.and(Filters.eq("_id", ID), Filters.eq("lockedBy", owner())), extend)
                .getMatchedCount() == 1;
    }

    @Override
    protected void release() {
        this.collection.updateOne(Filters.and(Filters.eq("_id", ID), Filters.eq("lockedBy", owner())),
                Updates.combine(Updates.set("lockedBy", null), Updates.set("lockedAt", null),
                        Updates.set("expiresAt", null)));
    }
}
