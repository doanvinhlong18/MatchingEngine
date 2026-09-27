package vn.softdreams.materialmatchingservice.cdc;

import com.fasterxml.jackson.databind.JsonNode;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.stereotype.Component;
import vn.softdreams.materialmatchingservice.query.QueryNormalizer;
import vn.softdreams.materialmatchingservice.util.SqlServerUuidCodec;

@Component
public class CdcChangeMapper {
    private final CdcNormalizerProperties properties;
    private final RawCdcParser parser;
    private final CdcImpactRepository impactRepository;
    private final QueryNormalizer queryNormalizer;
    private final MeterRegistry meterRegistry;

    public CdcChangeMapper(
        CdcNormalizerProperties properties,
        RawCdcParser parser,
        CdcImpactRepository impactRepository,
        QueryNormalizer queryNormalizer,
        MeterRegistry meterRegistry
    ) {
        this.properties = properties;
        this.parser = parser;
        this.impactRepository = impactRepository;
        this.queryNormalizer = queryNormalizer;
        this.meterRegistry = meterRegistry;
    }

    public List<NormalizedKafkaRecord> map(ConsumerRecord<String, String> record) {
        CdcSourceContext source = properties.resolveRawTopic(record.topic());
        long startedAt = System.nanoTime();
        try {
        counter(source, "input").increment();
        if (record.value() == null) {
            counter(source, "tombstone").increment();
            counter(source, "noop").increment();
            return List.of();
        }
        RawCdcEvent event = parser.parse(record, source);
        SourcePositionV1 position = new SourcePositionV1(
            event.getChangeLsn(),
            event.getCommitLsn(),
            event.getTransactionId(),
            event.getSourceTimestampMs(),
            record.topic(),
            record.partition(),
            record.offset()
        );
        List<NormalizedKafkaRecord> result;
        switch (source.getTable()) {
            case MATERIAL_GOODS:
                result = mapMaterialGoods(source, event, position);
                break;
            case MATERIAL_GOODS_CONVERT_UNIT:
                result = mapConvertUnit(source, event, position);
                break;
            case UNIT:
                result = mapUnit(source, event, position);
                break;
            case MATERIAL_ALIAS:
                result = mapAlias(source, event, position);
                break;
            default:
                throw new PoisonCdcRecordException("No mapper for table " + source.getTable());
        }
        counter(source, "mapped").increment();
        return result;
        } finally {
            meterRegistry.timer(
                "material_matching.cdc.normalizer.processing",
                "source", source.getSourceId(),
                "table", source.getTable().getTableName()
            ).record(System.nanoTime() - startedAt, TimeUnit.NANOSECONDS);
        }
    }

    private List<NormalizedKafkaRecord> mapMaterialGoods(
        CdcSourceContext source,
        RawCdcEvent event,
        SourcePositionV1 position
    ) {
        if (event.getOperation() == CdcOperation.UPDATE) {
            UUID beforeId = requiredUuid(event.getBefore(), "ID");
            UUID afterId = requiredUuid(event.getAfter(), "ID");
            if (!beforeId.equals(afterId)) {
                throw new PoisonCdcRecordException("MaterialGoods ID changed in update event");
            }
            UUID beforeCompany = requiredUuid(event.getBefore(), "CompanyID");
            UUID afterCompany = requiredUuid(event.getAfter(), "CompanyID");
            if (!beforeCompany.equals(afterCompany)) {
                List<NormalizedKafkaRecord> records = new ArrayList<>();
                records.add(materialRecord(source, event, position, beforeCompany, beforeId, "MATERIAL_GOODS_SCOPE_REMOVED"));
                records.add(materialRecord(source, event, position, afterCompany, afterId, "MATERIAL_GOODS_CHANGED"));
                return records;
            }
        }
        JsonNode row = event.getOperation() == CdcOperation.DELETE ? event.getBefore() : event.getAfter();
        return List.of(
            materialRecord(
                source,
                event,
                position,
                requiredUuid(row, "CompanyID"),
                requiredUuid(row, "ID"),
                event.getOperation() == CdcOperation.DELETE ? "MATERIAL_GOODS_DELETED" : "MATERIAL_GOODS_CHANGED"
            )
        );
    }

    private List<NormalizedKafkaRecord> mapConvertUnit(
        CdcSourceContext source,
        RawCdcEvent event,
        SourcePositionV1 position
    ) {
        Set<UUID> parentIds = new LinkedHashSet<>();
        addUuidIfPresent(parentIds, event.getBefore(), "MaterialGoodsID");
        addUuidIfPresent(parentIds, event.getAfter(), "MaterialGoodsID");
        if (parentIds.isEmpty()) {
            throw new PoisonCdcRecordException("MaterialGoodsConvertUnit has no MaterialGoodsID");
        }
        Map<UUID, UUID> companies = impactRepository.findCompanyIds(source.getRoutingKey(), parentIds);
        List<NormalizedKafkaRecord> records = new ArrayList<>();
        for (UUID parentId : parentIds) {
            UUID companyId = companies.get(parentId);
            if (companyId == null) {
                counter(source, "missing_parent_noop").increment();
                counter(source, "noop").increment();
                continue;
            }
            records.add(materialRecord(source, event, position, companyId, parentId, "CONVERT_UNIT_CHANGED"));
        }
        return records;
    }

    private List<NormalizedKafkaRecord> mapUnit(
        CdcSourceContext source,
        RawCdcEvent event,
        SourcePositionV1 position
    ) {
        JsonNode row = event.getAfter() != null ? event.getAfter() : event.getBefore();
        UUID unitId = requiredUuid(row, "ID");
        Map<UUID, ImpactTarget> distinct = new LinkedHashMap<>();
        UUID lastId = null;
        while (true) {
            List<ImpactTarget> page = impactRepository.findMaterialGoodsUsingUnit(
                source.getRoutingKey(),
                unitId,
                lastId,
                properties.getFanoutPageSize()
            );
            if (page.isEmpty()) {
                break;
            }
            for (ImpactTarget target : page) {
                distinct.put(target.getMaterialGoodsId(), target);
            }
            UUID nextLastId = page.get(page.size() - 1).getMaterialGoodsId();
            if (nextLastId.equals(lastId)) {
                throw new IllegalStateException("Unit fan-out cursor did not advance");
            }
            lastId = nextLastId;
            if (page.size() < properties.getFanoutPageSize()) {
                break;
            }
        }
        DistributionSummary
            .builder("material_matching.cdc.normalizer.unit_fanout")
            .tag("source", source.getSourceId())
            .register(meterRegistry)
            .record(distinct.size());
        if (distinct.isEmpty()) {
            counter(source, "noop").increment();
        }
        List<NormalizedKafkaRecord> records = new ArrayList<>();
        for (ImpactTarget target : distinct.values()) {
            records.add(
                materialRecord(
                    source,
                    event,
                    position,
                    target.getCompanyId(),
                    target.getMaterialGoodsId(),
                    "UNIT_CHANGED"
                )
            );
        }
        return records;
    }

    private List<NormalizedKafkaRecord> mapAlias(
        CdcSourceContext source,
        RawCdcEvent event,
        SourcePositionV1 position
    ) {
        if (event.getOperation() == CdcOperation.UPDATE) {
            AliasIdentity before = aliasIdentity(event.getBefore());
            AliasIdentity after = aliasIdentity(event.getAfter());
            if (!before.key(source.getSourceId()).equals(after.key(source.getSourceId()))) {
                return List.of(
                    aliasRecord(source, event, position, before, "ALIAS_REMOVED"),
                    aliasRecord(source, event, position, after, "ALIAS_UPSERTED")
                );
            }
            return List.of(aliasRecord(source, event, position, after, "ALIAS_CHANGED"));
        }
        JsonNode row = event.getOperation() == CdcOperation.DELETE ? event.getBefore() : event.getAfter();
        return List.of(
            aliasRecord(
                source,
                event,
                position,
                aliasIdentity(row),
                event.getOperation() == CdcOperation.DELETE ? "ALIAS_REMOVED" : "ALIAS_UPSERTED"
            )
        );
    }

    private NormalizedKafkaRecord materialRecord(
        CdcSourceContext source,
        RawCdcEvent raw,
        SourcePositionV1 position,
        UUID companyId,
        UUID materialGoodsId,
        String reason
    ) {
        String key = source.getSourceId() + "|" + companyId + "|" + materialGoodsId;
        DirtyEventV1 event = new DirtyEventV1(
            eventId(position, key, reason),
            "MATERIAL_GOODS_DIRTY",
            source.getSourceId(),
            source.getDatabase(),
            source.getTable().getTableName(),
            raw.getOperation().getCode(),
            reason,
            companyId.toString(),
            materialGoodsId.toString(),
            null,
            null,
            null,
            position
        );
        return new NormalizedKafkaRecord(properties.getMaterialGoodsDirtyTopic(), key, event);
    }

    private NormalizedKafkaRecord aliasRecord(
        CdcSourceContext source,
        RawCdcEvent raw,
        SourcePositionV1 position,
        AliasIdentity alias,
        String reason
    ) {
        String key = alias.key(source.getSourceId());
        DirtyEventV1 event = new DirtyEventV1(
            eventId(position, key, reason),
            "MATERIAL_ALIAS_DIRTY",
            source.getSourceId(),
            source.getDatabase(),
            source.getTable().getTableName(),
            raw.getOperation().getCode(),
            reason,
            alias.companyId == null ? null : alias.companyId.toString(),
            null,
            alias.aliasId.toString(),
            alias.companyId == null ? "GLOBAL" : "COMPANY",
            alias.normalizedAlias,
            position
        );
        return new NormalizedKafkaRecord(properties.getMaterialAliasDirtyTopic(), key, event);
    }

    private AliasIdentity aliasIdentity(JsonNode row) {
        UUID aliasId = requiredUuid(row, "ID");
        UUID companyId = optionalUuid(row, "CompanyID");
        String alias = requiredText(row, "Alias");
        String normalized = queryNormalizer.toSemanticText(alias).toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            throw new PoisonCdcRecordException("Alias normalizes to an empty key");
        }
        return new AliasIdentity(aliasId, companyId, normalized);
    }

    private String eventId(SourcePositionV1 position, String key, String reason) {
        return position.getRawTopic() + ":" + position.getRawPartition() + ":" + position.getRawOffset() + ":" + key + ":" + reason;
    }

    private UUID requiredUuid(JsonNode row, String field) {
        UUID value = optionalUuid(row, field);
        if (value == null) {
            throw new PoisonCdcRecordException("Required UUID is missing: " + field);
        }
        return value;
    }

    private UUID optionalUuid(JsonNode row, String field) {
        if (row == null) {
            return null;
        }
        JsonNode value = row.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isTextual()) {
            throw new PoisonCdcRecordException(field + " must be a UUID string");
        }
        try {
            return SqlServerUuidCodec.toApplicationUuid(UUID.fromString(value.asText()));
        } catch (IllegalArgumentException e) {
            throw new PoisonCdcRecordException("Invalid UUID in " + field, e);
        }
    }

    private void addUuidIfPresent(Set<UUID> values, JsonNode row, String field) {
        UUID value = optionalUuid(row, field);
        if (value != null) {
            values.add(value);
        }
    }

    private String requiredText(JsonNode row, String field) {
        if (row == null || row.get(field) == null || !row.get(field).isTextual() || row.get(field).asText().trim().isEmpty()) {
            throw new PoisonCdcRecordException("Required text is missing: " + field);
        }
        return row.get(field).asText();
    }

    private io.micrometer.core.instrument.Counter counter(CdcSourceContext source, String outcome) {
        return meterRegistry.counter(
            "material_matching.cdc.normalizer.records",
            "source",
            source.getSourceId(),
            "table",
            source.getTable().getTableName(),
            "outcome",
            outcome
        );
    }

    private static class AliasIdentity {
        private final UUID aliasId;
        private final UUID companyId;
        private final String normalizedAlias;

        private AliasIdentity(UUID aliasId, UUID companyId, String normalizedAlias) {
            this.aliasId = aliasId;
            this.companyId = companyId;
            this.normalizedAlias = normalizedAlias;
        }

        private String key(String sourceId) {
            return sourceId + "|" + (companyId == null ? "GLOBAL" : companyId.toString()) + "|" + normalizedAlias;
        }
    }
}
