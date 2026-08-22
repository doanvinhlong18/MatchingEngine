package vn.softdreams.materialmatchingservice.cdc;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.stereotype.Component;

@Component
public class RawCdcParser {
    private final ObjectMapper objectMapper;

    public RawCdcParser(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public RawCdcEvent parse(ConsumerRecord<String, String> record, CdcSourceContext expected) {
        if (record.value() == null) {
            return null;
        }
        final JsonNode envelope;
        try {
            envelope = objectMapper.readTree(record.value());
        } catch (JsonProcessingException e) {
            throw new PoisonCdcRecordException("CDC value is not valid JSON", e);
        }
        if (envelope == null || !envelope.isObject()) {
            throw new PoisonCdcRecordException("CDC value must be a JSON object");
        }

        CdcOperation operation = CdcOperation.fromCode(requiredText(envelope, "op"));
        JsonNode source = requiredObject(envelope, "source");
        String database = requiredText(source, "db");
        String table = requiredText(source, "table");
        if (!expected.getDatabase().equals(database) || !expected.getTable().getTableName().equals(table)) {
            throw new PoisonCdcRecordException(
                "CDC source metadata does not match topic: expected " + expected.getDatabase() + "/" +
                expected.getTable().getTableName() + " but got " + database + "/" + table
            );
        }

        JsonNode before = nullableObject(envelope.get("before"), "before");
        JsonNode after = nullableObject(envelope.get("after"), "after");
        if ((operation == CdcOperation.CREATE || operation == CdcOperation.READ) && after == null) {
            throw new PoisonCdcRecordException(operation.getCode() + " event requires after");
        }
        if (operation == CdcOperation.DELETE && before == null) {
            throw new PoisonCdcRecordException("d event requires before");
        }
        if (operation == CdcOperation.UPDATE && (before == null || after == null)) {
            throw new PoisonCdcRecordException("u event requires before and after");
        }

        JsonNode transaction = requiredObject(envelope, "transaction");
        return new RawCdcEvent(
            operation,
            before,
            after,
            database,
            table,
            requiredText(source, "change_lsn"),
            requiredText(source, "commit_lsn"),
            requiredText(transaction, "id"),
            requiredLong(source, "ts_ms")
        );
    }

    private JsonNode requiredObject(JsonNode parent, String field) {
        JsonNode value = parent.get(field);
        if (value == null || !value.isObject()) {
            throw new PoisonCdcRecordException("Required object is missing: " + field);
        }
        return value;
    }

    private JsonNode nullableObject(JsonNode value, String field) {
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isObject()) {
            throw new PoisonCdcRecordException(field + " must be an object or null");
        }
        return value;
    }

    private String requiredText(JsonNode parent, String field) {
        JsonNode value = parent.get(field);
        if (value == null || !value.isTextual() || value.asText().trim().isEmpty()) {
            throw new PoisonCdcRecordException("Required text is missing: " + field);
        }
        return value.asText();
    }

    private long requiredLong(JsonNode parent, String field) {
        JsonNode value = parent.get(field);
        if (value == null || !value.canConvertToLong()) {
            throw new PoisonCdcRecordException("Required long is missing: " + field);
        }
        return value.asLong();
    }
}
