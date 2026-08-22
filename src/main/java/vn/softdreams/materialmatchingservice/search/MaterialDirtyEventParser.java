package vn.softdreams.materialmatchingservice.search;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.stereotype.Component;
import vn.softdreams.materialmatchingservice.cdc.PoisonCdcRecordException;

@Component
public class MaterialDirtyEventParser {
    private final ObjectMapper objectMapper;
    private final CdcSourceRegistry sourceRegistry;

    public MaterialDirtyEventParser(ObjectMapper objectMapper, CdcSourceRegistry sourceRegistry) {
        this.objectMapper = objectMapper;
        this.sourceRegistry = sourceRegistry;
    }

    public MaterialDirtyEvent parse(ConsumerRecord<String, String> record) {
        if (record.value() == null || record.value().trim().isEmpty()) {
            throw new PoisonCdcRecordException("Dirty event payload is null or empty");
        }
        try {
            JsonNode root = objectMapper.readTree(record.value());
            if (root.path("schemaVersion").asInt(-1) != 1) { throw poison("Unsupported dirty-event schemaVersion"); }
            if (!"MATERIAL_GOODS_DIRTY".equals(root.path("eventType").asText())) { throw poison("Unsupported dirty eventType"); }
            String sourceId = required(root, "sourceId");
            String database = required(root, "database");
            CdcSourceRegistry.Source source = sourceRegistry.requireBySourceId(sourceId);
            if (!source.getDatabase().equalsIgnoreCase(database)) { throw poison("Dirty source database does not match source registry"); }
            UUID companyId = uuid(root, "companyId");
            UUID materialGoodsId = uuid(root, "materialGoodsId");
            String expectedKey = sourceId + "|" + companyId + "|" + materialGoodsId;
            if (!expectedKey.equals(record.key())) { throw poison("Dirty key does not match aggregate identity"); }
            Map<String, Object> sourcePosition = root.has("sourcePosition")
                ? objectMapper.convertValue(root.path("sourcePosition"), new TypeReference<Map<String, Object>>() {})
                : new LinkedHashMap<>();
            return new MaterialDirtyEvent(sourceId, database, companyId, materialGoodsId, sourcePosition);
        } catch (PoisonCdcRecordException e) {
            throw e;
        } catch (IOException | IllegalArgumentException e) {
            throw new PoisonCdcRecordException("Malformed material dirty event", e);
        }
    }

    private static String required(JsonNode root, String field) {
        String value = root.path(field).asText(null);
        if (value == null || value.trim().isEmpty()) { throw poison("Missing dirty field: " + field); }
        return value;
    }

    private static UUID uuid(JsonNode root, String field) {
        try { return UUID.fromString(required(root, field)); }
        catch (IllegalArgumentException e) { throw poison("Invalid UUID dirty field: " + field); }
    }

    private static PoisonCdcRecordException poison(String message) { return new PoisonCdcRecordException(message); }
}
