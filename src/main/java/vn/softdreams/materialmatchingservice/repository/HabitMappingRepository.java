package vn.softdreams.materialmatchingservice.repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.persistence.EntityManager;
import javax.persistence.PersistenceContext;
import org.springframework.stereotype.Repository;

@Repository
public class HabitMappingRepository {
    @PersistenceContext
    private EntityManager entityManager;

    public boolean tryAcquireBatchLock() {
        Number result = (Number) entityManager.createNativeQuery(
            "SET NOCOUNT ON; DECLARE @lockResult int; " +
                "EXEC @lockResult = sp_getapplock @Resource = 'material-matching-habit', " +
                "@LockMode = 'Exclusive', @LockOwner = 'Transaction', @LockTimeout = 0; SELECT @lockResult")
            .getSingleResult();
        return result != null && result.intValue() >= 0;
    }

    public List<Event> findPending() {
        List<Object[]> rows = entityManager.createNativeQuery(
            "SELECT TOP (100) CAST(ID AS varchar(36)), CAST(CompanyID AS varchar(36)), UserID, " +
                "InvoiceID, ExternalItemID, RawInput, CAST(MaterialGoodsID AS varchar(36)), " +
                "CAST(Top1MaterialGoodsID AS varchar(36)), FeedbackEventID, CreatedDate, ActionType " +
                "FROM MaterialGoodsMappingHistory WITH (UPDLOCK, READPAST) " +
                "WHERE FeedbackEventID IS NOT NULL AND ProcessedAt IS NULL ORDER BY CreatedDate, ID")
            .getResultList();
        List<Event> events = new ArrayList<>(rows.size());
        for (Object[] row : rows) {
            events.add(new Event(UUID.fromString(row[0].toString()), UUID.fromString(row[1].toString()),
                (String) row[2], (String) row[3], (String) row[4], (String) row[5],
                row[6] == null ? null : UUID.fromString(row[6].toString()),
                row[7] == null ? null : UUID.fromString(row[7].toString()),
                (String) row[8], ((Timestamp) row[9]).toLocalDateTime(), (String) row[10]));
        }
        return events;
    }

    public void markProcessed(UUID id) {
        entityManager.createNativeQuery("UPDATE MaterialGoodsMappingHistory SET ProcessedAt = SYSDATETIME() " +
                "WHERE ID = CONVERT(uniqueidentifier, :id)")
            .setParameter("id", id.toString()).executeUpdate();
    }

    public void markProcessed(UUID id, String normalized) {
        entityManager.createNativeQuery("UPDATE MaterialGoodsMappingHistory SET ProcessedAt = SYSDATETIME(), " +
                "NormalizedInput = :normalized WHERE ID = CONVERT(uniqueidentifier, :id)")
            .setParameter("normalized", normalized).setParameter("id", id.toString()).executeUpdate();
    }

    public Current findCurrent(UUID company, String invoice, String item) {
        List<Object[]> rows = entityManager.createNativeQuery(
            "SELECT UserID, QueryKeyVersion, QueryKey, CAST(MaterialGoodsID AS varchar(36)), " +
                "CAST(RejectedMaterialGoodsID AS varchar(36)), " +
                "FeedbackEventID, EventCreatedAt FROM MaterialGoodsMappingCurrent WITH (UPDLOCK, HOLDLOCK) " +
                "WHERE CompanyID = CONVERT(uniqueidentifier, :company) AND InvoiceID = :invoice AND ExternalItemID = :item")
            .setParameter("company", company.toString()).setParameter("invoice", invoice)
            .setParameter("item", item).getResultList();
        if (rows.isEmpty()) { return null; }
        Object[] row = rows.get(0);
        return new Current((String) row[0], ((Number) row[1]).intValue(), (String) row[2],
            row[3] == null ? null : UUID.fromString(row[3].toString()),
            row[4] == null ? null : UUID.fromString(row[4].toString()),
            (String) row[5], ((Timestamp) row[6]).toLocalDateTime());
    }

    public void insertCurrent(Event event, int version, String key, UUID rejected) {
        entityManager.createNativeQuery("INSERT INTO MaterialGoodsMappingCurrent " +
            "(CompanyID, InvoiceID, ExternalItemID, FeedbackEventID, UserID, QueryKeyVersion, QueryKey, " +
            "MaterialGoodsID, RejectedMaterialGoodsID, EventCreatedAt) " +
            "VALUES (CONVERT(uniqueidentifier, :company), :invoice, :item, :event, :user, :version, :key, " +
            "CONVERT(uniqueidentifier, :goods), CONVERT(uniqueidentifier, :rejected), :created)")
            .setParameter("company", event.companyId.toString()).setParameter("invoice", event.invoiceId)
            .setParameter("item", event.itemId).setParameter("event", event.eventId)
            .setParameter("user", event.userId).setParameter("version", version)
            .setParameter("key", key).setParameter("goods", event.materialId == null ? null : event.materialId.toString())
            .setParameter("rejected", rejected == null ? null : rejected.toString())
            .setParameter("created", Timestamp.valueOf(event.createdAt)).executeUpdate();
    }

    public void updateCurrent(Event event, int version, String key, UUID rejected) {
        entityManager.createNativeQuery("UPDATE MaterialGoodsMappingCurrent SET FeedbackEventID=:event, UserID=:user, " +
            "QueryKeyVersion=:version, QueryKey=:key, MaterialGoodsID=CONVERT(uniqueidentifier, :goods), " +
            "RejectedMaterialGoodsID=CONVERT(uniqueidentifier, :rejected), " +
            "EventCreatedAt=:created WHERE CompanyID=CONVERT(uniqueidentifier, :company) " +
            "AND InvoiceID=:invoice AND ExternalItemID=:item")
            .setParameter("event", event.eventId).setParameter("user", event.userId)
            .setParameter("version", version).setParameter("key", key)
            .setParameter("goods", event.materialId == null ? null : event.materialId.toString())
            .setParameter("rejected", rejected == null ? null : rejected.toString())
            .setParameter("created", Timestamp.valueOf(event.createdAt))
            .setParameter("company", event.companyId.toString()).setParameter("invoice", event.invoiceId)
            .setParameter("item", event.itemId).executeUpdate();
    }

    public void adjust(UUID company, String user, int version, String key, UUID goods, int positive, int negative) {
        entityManager.createNativeQuery("MERGE MaterialGoodsMappingMemory WITH (HOLDLOCK) AS target USING " +
            "(SELECT CONVERT(uniqueidentifier, :company) AS CompanyID, :user AS UserID, :version AS QueryKeyVersion, " +
            ":key AS QueryKey, CONVERT(uniqueidentifier, :goods) AS MaterialGoodsID) AS source " +
            "ON target.CompanyID=source.CompanyID AND target.UserID=source.UserID AND " +
            "target.QueryKeyVersion=source.QueryKeyVersion AND target.QueryKey=source.QueryKey AND " +
            "target.MaterialGoodsID=source.MaterialGoodsID " +
            "WHEN MATCHED THEN UPDATE SET PositiveCount=target.PositiveCount+:positive, NegativeCount=target.NegativeCount+:negative " +
            "WHEN NOT MATCHED THEN INSERT (CompanyID,UserID,QueryKeyVersion,QueryKey,MaterialGoodsID,PositiveCount,NegativeCount) " +
            "VALUES (source.CompanyID,source.UserID,source.QueryKeyVersion,source.QueryKey,source.MaterialGoodsID,:positive,:negative);")
            .setParameter("company", company.toString()).setParameter("user", user)
            .setParameter("version", version).setParameter("key", key).setParameter("goods", goods.toString())
            .setParameter("positive", positive).setParameter("negative", negative).executeUpdate();
    }

    public static class Event {
        public final UUID id, companyId, materialId, top1;
        public final String userId, invoiceId, itemId, rawInput, eventId, actionType;
        public final LocalDateTime createdAt;

        public Event(UUID id, UUID companyId, String userId, String invoiceId, String itemId, String rawInput,
            UUID materialId, UUID top1, String eventId, LocalDateTime createdAt, String actionType) {
            this.id = id; this.companyId = companyId; this.userId = userId; this.invoiceId = invoiceId;
            this.itemId = itemId; this.rawInput = rawInput; this.materialId = materialId; this.top1 = top1;
            this.eventId = eventId; this.createdAt = createdAt; this.actionType = actionType;
        }
    }

    public static class Current {
        public final String userId, key, eventId;
        public final int version;
        public final UUID materialId, rejectedId;
        public final LocalDateTime createdAt;

        public Current(String userId, int version, String key, UUID materialId, UUID rejectedId,
            String eventId, LocalDateTime createdAt) {
            this.userId = userId; this.version = version; this.key = key; this.materialId = materialId;
            this.rejectedId = rejectedId; this.eventId = eventId; this.createdAt = createdAt;
        }
    }
}
