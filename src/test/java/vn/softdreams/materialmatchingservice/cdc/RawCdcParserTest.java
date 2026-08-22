package vn.softdreams.materialmatchingservice.cdc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;

class RawCdcParserTest {
    private final RawCdcParser parser = new RawCdcParser(new ObjectMapper());

    @Test
    void parsesAllFourTablesAndAllFourOperations() {
        String row = row();
        for (CdcTable table : CdcTable.values()) {
            CdcSourceContext source = context(table);
            for (CdcOperation operation : CdcOperation.values()) {
                String before = operation == CdcOperation.CREATE || operation == CdcOperation.READ ? "null" : row;
                String after = operation == CdcOperation.DELETE ? "null" : row;
                RawCdcEvent event = parser.parse(record(source, envelope(table.getTableName(), operation.getCode(), before, after)), source);
                assertThat(event.getOperation()).isEqualTo(operation);
                assertThat(event.getTable()).isEqualTo(table.getTableName());
                assertThat(event.getChangeLsn()).isEqualTo("change-lsn");
                assertThat(event.getCommitLsn()).isEqualTo("commit-lsn");
                assertThat(event.getTransactionId()).isEqualTo("tx-1");
            }
        }
    }

    @Test
    void rejectsMismatchedMetadataMalformedJsonAndMissingImage() {
        CdcSourceContext source = context(CdcTable.MATERIAL_GOODS);
        String unit = envelope("Unit", "c", "null", row());
        assertThatThrownBy(() -> parser.parse(record(source, unit), source))
            .isInstanceOf(PoisonCdcRecordException.class).hasMessageContaining("does not match topic");
        assertThatThrownBy(() -> parser.parse(record(source, "not-json"), source))
            .isInstanceOf(PoisonCdcRecordException.class);
        assertThatThrownBy(() -> parser.parse(record(source, envelope("MaterialGoods", "d", "null", "null")), source))
            .isInstanceOf(PoisonCdcRecordException.class).hasMessageContaining("requires before");
    }

    private CdcSourceContext context(CdcTable table) {
        return new CdcSourceContext("eb99-gr1", "EB99_GR1", "133_1", "cdc.eb99-gr1", table);
    }

    private ConsumerRecord<String, String> record(CdcSourceContext source, String value) {
        String topic = source.getTopicPrefix() + "." + source.getDatabase() + ".dbo." + source.getTable().getTableName();
        return new ConsumerRecord<>(topic, 2, 17L, "key", value);
    }

    private String envelope(String table, String operation, String before, String after) {
        char q = 34;
        return "{" + q + "before" + q + ":" + before + "," + q + "after" + q + ":" + after
            + "," + q + "source" + q + ":{" + q + "db" + q + ":" + q + "EB99_GR1" + q
            + "," + q + "table" + q + ":" + q + table + q
            + "," + q + "change_lsn" + q + ":" + q + "change-lsn" + q
            + "," + q + "commit_lsn" + q + ":" + q + "commit-lsn" + q
            + "," + q + "ts_ms" + q + ":123456789}"
            + "," + q + "op" + q + ":" + q + operation + q
            + "," + q + "transaction" + q + ":{" + q + "id" + q + ":" + q + "tx-1" + q + "}}";
    }

    private String row() {
        char q = 34;
        return "{" + q + "ID" + q + ":" + q + "00000000-0000-0000-0000-000000000001" + q + "}";
    }
}
