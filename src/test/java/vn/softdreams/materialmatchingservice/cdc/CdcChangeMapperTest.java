package vn.softdreams.materialmatchingservice.cdc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import vn.softdreams.materialmatchingservice.query.QueryNormalizer;

class CdcChangeMapperTest {
    private static final UUID M1 = UUID.fromString("00000000-0000-0000-0000-000000000011");
    private static final UUID M2 = UUID.fromString("00000000-0000-0000-0000-000000000012");
    private static final UUID M3 = UUID.fromString("00000000-0000-0000-0000-000000000013");
    private static final UUID C1 = UUID.fromString("00000000-0000-0000-0000-000000000021");
    private static final UUID C2 = UUID.fromString("00000000-0000-0000-0000-000000000022");
    private static final UUID UNIT = UUID.fromString("00000000-0000-0000-0000-000000000031");
    private static final UUID ALIAS = UUID.fromString("00000000-0000-0000-0000-000000000041");

    private final ObjectMapper json = new ObjectMapper();
    private CdcNormalizerProperties properties;
    private CdcImpactRepository repository;
    private CdcChangeMapper mapper;

    @BeforeEach
    void setUp() {
        properties = properties();
        repository = mock(CdcImpactRepository.class);
        mapper = new CdcChangeMapper(properties, new RawCdcParser(json), repository, new QueryNormalizer(), new SimpleMeterRegistry());
    }

    @Test
    void materialCompanyMoveEmitsOldRemovalAndNewUpsert() throws Exception {
        List<NormalizedKafkaRecord> result = mapper.map(record(
            CdcTable.MATERIAL_GOODS,
            100L,
            "u",
            row("ID", M1, "CompanyID", C1),
            row("ID", M1, "CompanyID", C2)
        ));

        assertThat(result).extracting(NormalizedKafkaRecord::getKey).containsExactly(
            "eb99-gr1|" + C1 + "|" + M1,
            "eb99-gr1|" + C2 + "|" + M1
        );
        assertThat(result).extracting(r -> r.getEvent().getReason())
            .containsExactly("MATERIAL_GOODS_SCOPE_REMOVED", "MATERIAL_GOODS_CHANGED");
        assertThat(result.get(0).getEvent().getSourcePosition().getRawOffset()).isEqualTo(100L);
        assertThat(mapper.map(record(CdcTable.MATERIAL_GOODS, 100L, "u", row("ID", M1, "CompanyID", C1), row("ID", M1, "CompanyID", C2)))
            .get(0).getEvent().getEventId()).isEqualTo(result.get(0).getEvent().getEventId());
    }

    @Test
    void convertUnitMoveDirtiesBothParentsAndMissingParentIsNoOp() throws Exception {
        when(repository.findCompanyIds(eq("133_1"), any(Set.class))).thenReturn(Map.of(M1, C1, M2, C2));
        List<NormalizedKafkaRecord> result = mapper.map(record(
            CdcTable.MATERIAL_GOODS_CONVERT_UNIT,
            101L,
            "u",
            row("MaterialGoodsID", M1),
            row("MaterialGoodsID", M2)
        ));
        assertThat(result).extracting(NormalizedKafkaRecord::getKey).containsExactly(
            "eb99-gr1|" + C1 + "|" + M1,
            "eb99-gr1|" + C2 + "|" + M2
        );

        when(repository.findCompanyIds(eq("133_1"), any(Set.class))).thenReturn(Map.of());
        assertThat(mapper.map(record(CdcTable.MATERIAL_GOODS_CONVERT_UNIT, 102L, "d", row("MaterialGoodsID", M1), null)))
            .isEmpty();
    }

    @Test
    void unitFanoutUsesKeysetPagesAndDeduplicates() throws Exception {
        properties.setFanoutPageSize(2);
        when(repository.findMaterialGoodsUsingUnit("133_1", UNIT, null, 2)).thenReturn(List.of(
            new ImpactTarget(M1, C1), new ImpactTarget(M2, C2)
        ));
        when(repository.findMaterialGoodsUsingUnit("133_1", UNIT, M2, 2)).thenReturn(List.of(
            new ImpactTarget(M1, C1), new ImpactTarget(M3, C1)
        ));
        when(repository.findMaterialGoodsUsingUnit("133_1", UNIT, M3, 2)).thenReturn(List.of());

        List<NormalizedKafkaRecord> result = mapper.map(record(
            CdcTable.UNIT, 103L, "u", row("ID", UNIT), row("ID", UNIT)
        ));

        assertThat(result).hasSize(3);
        assertThat(result).extracting(NormalizedKafkaRecord::getKey).containsExactly(
            "eb99-gr1|" + C1 + "|" + M1,
            "eb99-gr1|" + C2 + "|" + M2,
            "eb99-gr1|" + C1 + "|" + M3
        );
        assertThat(result).allSatisfy(r -> assertThat(r.getEvent().getReason()).isEqualTo("UNIT_CHANGED"));
    }

    @Test
    void aliasScopeAndKeyChangeEmitsRemovalThenUpsert() throws Exception {
        ObjectNode before = row("ID", ALIAS, "Alias", "Bút bi");
        before.putNull("CompanyID");
        ObjectNode after = row("ID", ALIAS, "CompanyID", C1);
        after.put("Alias", "Bút mực");

        List<NormalizedKafkaRecord> result = mapper.map(record(CdcTable.MATERIAL_ALIAS, 104L, "u", before, after));

        assertThat(result).extracting(NormalizedKafkaRecord::getKey).containsExactly(
            "eb99-gr1|GLOBAL|bút bi",
            "eb99-gr1|" + C1 + "|bút mực"
        );
        assertThat(result).extracting(r -> r.getEvent().getReason()).containsExactly("ALIAS_REMOVED", "ALIAS_UPSERTED");
    }

    @Test
    void convertsSqlServerUuidOrderBeforePublishingDirtyEvent() throws Exception {
        UUID databaseMaterialId = UUID.fromString("67452301-ab89-efcd-8123-456789abcdef");
        UUID databaseCompanyId = UUID.fromString("45adcdbe-f875-ac45-96f1-be2877445642");

        List<NormalizedKafkaRecord> result = mapper.map(record(
            CdcTable.MATERIAL_GOODS,
            105L,
            "c",
            null,
            row("ID", databaseMaterialId, "CompanyID", databaseCompanyId)
        ));

        assertThat(result).extracting(NormalizedKafkaRecord::getKey).containsExactly(
            "eb99-gr1|becdad45-75f8-45ac-96f1-be2877445642|01234567-89ab-cdef-8123-456789abcdef"
        );
    }

    private CdcNormalizerProperties properties() {
        CdcNormalizerProperties value = new CdcNormalizerProperties();
        CdcNormalizerProperties.Source source = new CdcNormalizerProperties.Source();
        source.setDatabase("EB99_GR1");
        source.setRoutingKey("133_1");
        source.setTopicPrefix("cdc.eb99-gr1");
        Map<String, CdcNormalizerProperties.Source> sources = new LinkedHashMap<>();
        sources.put("eb99-gr1", source);
        value.setSources(sources);
        return value;
    }

    private ObjectNode row(String key, Object value) {
        ObjectNode row = json.createObjectNode();
        put(row, key, value);
        return row;
    }

    private ObjectNode row(String key1, Object value1, String key2, Object value2) {
        ObjectNode row = row(key1, value1);
        put(row, key2, value2);
        return row;
    }

    private void put(ObjectNode row, String key, Object value) {
        if (value instanceof UUID) {
            row.put(key, value.toString());
        } else {
            row.put(key, String.valueOf(value));
        }
    }

    private ConsumerRecord<String, String> record(
        CdcTable table,
        long offset,
        String operation,
        JsonNode before,
        JsonNode after
    ) throws Exception {
        ObjectNode envelope = json.createObjectNode();
        if (before == null) envelope.putNull("before"); else envelope.set("before", before);
        if (after == null) envelope.putNull("after"); else envelope.set("after", after);
        ObjectNode source = envelope.putObject("source");
        source.put("db", "EB99_GR1");
        source.put("table", table.getTableName());
        source.put("change_lsn", "change-lsn");
        source.put("commit_lsn", "commit-lsn");
        source.put("ts_ms", 123L);
        envelope.put("op", operation);
        envelope.putObject("transaction").put("id", "tx-1");
        return new ConsumerRecord<>(
            "cdc.eb99-gr1.EB99_GR1.dbo." + table.getTableName(),
            0,
            offset,
            "key",
            json.writeValueAsString(envelope)
        );
    }
}
