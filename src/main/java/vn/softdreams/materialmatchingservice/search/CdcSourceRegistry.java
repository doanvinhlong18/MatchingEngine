package vn.softdreams.materialmatchingservice.search;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;
import vn.softdreams.materialmatchingservice.cdc.CdcNormalizerProperties;

@Component
public class CdcSourceRegistry {
    private final CdcNormalizerProperties normalizerProperties;

    public CdcSourceRegistry(CdcNormalizerProperties normalizerProperties) {
        this.normalizerProperties = normalizerProperties;
    }

    public Optional<Source> findBySourceId(String sourceId) {
        CdcNormalizerProperties.Source configured = normalizerProperties.getSources().get(sourceId);
        return configured == null ? Optional.empty() : Optional.of(toSource(sourceId, configured));
    }

    public Source requireBySourceId(String sourceId) {
        return findBySourceId(sourceId).orElseThrow(() -> new IllegalArgumentException("Unknown CDC source: " + sourceId));
    }

    public Optional<Source> findByRoutingKey(String routingKey) {
        if (routingKey == null) { return Optional.empty(); }
        for (Map.Entry<String, CdcNormalizerProperties.Source> entry : normalizerProperties.getSources().entrySet()) {
            CdcNormalizerProperties.Source source = entry.getValue();
            if (routingKey.equals(source.getRoutingKey()) || source.getRoutingKeys().contains(routingKey)) {
                return Optional.of(toSource(entry.getKey(), source));
            }
        }
        return Optional.empty();
    }

    public List<Source> all() {
        List<Source> result = new ArrayList<>();
        for (Map.Entry<String, CdcNormalizerProperties.Source> entry : normalizerProperties.getSources().entrySet()) {
            result.add(toSource(entry.getKey(), entry.getValue()));
        }
        return Collections.unmodifiableList(result);
    }

    private Source toSource(String sourceId, CdcNormalizerProperties.Source configured) {
        List<String> routingKeys = new ArrayList<>(configured.getRoutingKeys());
        if (configured.getRoutingKey() != null && !routingKeys.contains(configured.getRoutingKey())) {
            routingKeys.add(0, configured.getRoutingKey());
        }
        return new Source(sourceId, configured.getDatabase(), configured.getRoutingKey(), routingKeys);
    }

    public static class Source {
        private final String sourceId;
        private final String database;
        private final String primaryRoutingKey;
        private final List<String> routingKeys;

        Source(String sourceId, String database, String primaryRoutingKey, List<String> routingKeys) {
            this.sourceId = sourceId;
            this.database = database;
            this.primaryRoutingKey = primaryRoutingKey;
            this.routingKeys = Collections.unmodifiableList(routingKeys);
        }

        public String getSourceId() { return sourceId; }
        public String getDatabase() { return database; }
        public String getPrimaryRoutingKey() { return primaryRoutingKey; }
        public List<String> getRoutingKeys() { return routingKeys; }
    }
}
