package vn.softdreams.materialmatchingservice.search;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.LoggerFactory;

public class HistoryLogCapture implements AutoCloseable {
    private final Logger logger = (Logger) LoggerFactory.getLogger("MATERIAL_ADAPTIVE_HISTORY");
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private final ch.qos.logback.classic.Level previousLevel = logger.getLevel();

    public HistoryLogCapture() { logger.setLevel(ch.qos.logback.classic.Level.INFO); appender.start(); logger.addAppender(appender); }

    public List<JsonNode> events(String type) throws Exception {
        List<JsonNode> result = new ArrayList<>();
        for (ILoggingEvent event : appender.list) {
            // One physical line per JSONL event, including queries containing newlines.
            org.assertj.core.api.Assertions.assertThat(event.getFormattedMessage()).doesNotContain("\n", "\r");
            JsonNode row = new ObjectMapper().readTree(event.getFormattedMessage());
            if (type.equals(row.path("eventType").asText())) { result.add(row); }
        }
        return result;
    }

    @Override public void close() { logger.detachAppender(appender); appender.stop(); logger.setLevel(previousLevel); }
}
