package vn.softdreams.materialmatchingservice.search;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

/** JSONL diagnostics only; logging must never change matching decisions or fail an RPC. */
public final class MatchingHistoryLog {
    private static final Logger LOG = LoggerFactory.getLogger("MATERIAL_ADAPTIVE_HISTORY");
    private static final Logger ERRORS = LoggerFactory.getLogger(MatchingHistoryLog.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String RUN_ID = UUID.randomUUID().toString();

    private MatchingHistoryLog() {}

    public static void write(String type, Map<String, Object> fields) {
        try {
            Map<String, Object> event = new LinkedHashMap<>();
            event.put("schemaVersion", "matching-history.v1");
            event.put("timestamp", Instant.now().toString());
            event.put("runId", RUN_ID);
            event.put("requestId", MDC.get("matchRequestId"));
            event.put("eventType", type);
            event.putAll(fields);
            LOG.info("{}", MAPPER.writeValueAsString(event));
        } catch (Exception error) {
            ERRORS.warn("Matching history was not written: {}", error.getClass().getSimpleName());
        }
    }
}
