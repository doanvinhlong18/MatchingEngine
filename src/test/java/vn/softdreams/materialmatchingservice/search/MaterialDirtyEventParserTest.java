package vn.softdreams.materialmatchingservice.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Collections;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import vn.softdreams.materialmatchingservice.cdc.CdcNormalizerProperties;
import vn.softdreams.materialmatchingservice.cdc.PoisonCdcRecordException;

class MaterialDirtyEventParserTest {
    private final UUID companyId = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private final UUID materialId = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private final MaterialDirtyEventParser parser = new MaterialDirtyEventParser(new ObjectMapper(), registry());

    @Test void parsesIdentityAndPosition() {
        MaterialDirtyEvent event = parser.parse(record(key(), payload("eb99-gr1", "EB99_GR1")));
        assertThat(event.aggregateKey()).isEqualTo(key());
        assertThat(event.getSourcePosition()).containsEntry("commitLsn", "0001");
    }

    @Test void rejectsWrongIdentityOrSource() {
        assertThatThrownBy(() -> parser.parse(record("wrong", payload("eb99-gr1", "EB99_GR1"))))
            .isInstanceOf(PoisonCdcRecordException.class).hasMessageContaining("key");
        assertThatThrownBy(() -> parser.parse(record(key(), payload("eb99-gr1", "OTHER"))))
            .isInstanceOf(PoisonCdcRecordException.class).hasMessageContaining("database");
    }

    private CdcSourceRegistry registry() {
        CdcNormalizerProperties properties = new CdcNormalizerProperties();
        CdcNormalizerProperties.Source source = new CdcNormalizerProperties.Source();
        source.setDatabase("EB99_GR1"); source.setRoutingKey("133_1");
        properties.setSources(Collections.singletonMap("eb99-gr1", source));
        return new CdcSourceRegistry(properties);
    }

    private ConsumerRecord<String, String> record(String key, String value) {
        return new ConsumerRecord<>("material-goods-dirty-v1", 2, 100L, key, value);
    }

    private String key() { return "eb99-gr1|" + companyId + "|" + materialId; }

    private String payload(String source, String database) {
        char q = 34;
        return "{" + q + "schemaVersion" + q + ":1," + q + "eventType" + q + ":" + q + "MATERIAL_GOODS_DIRTY" + q +
            "," + q + "sourceId" + q + ":" + q + source + q + "," + q + "database" + q + ":" + q + database + q +
            "," + q + "companyId" + q + ":" + q + companyId + q + "," + q + "materialGoodsId" + q + ":" + q + materialId + q +
            "," + q + "sourcePosition" + q + ":{" + q + "commitLsn" + q + ":" + q + "0001" + q + "}}";
    }
}
