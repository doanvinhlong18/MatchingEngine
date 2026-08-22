package vn.softdreams.materialmatchingservice.cdc;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "material-matching.cdc.normalizer")
public class CdcNormalizerProperties {
    private boolean enabled;
    private String bootstrapServers = "localhost:9092";
    private String groupId = "material-change-normalizer-v1";
    private String retryGroupId = "material-change-normalizer-retry-v1";
    private int concurrency = 6;
    private int retryConcurrency = 3;
    private int fanoutPageSize = 500;
    private Duration pollTimeout = Duration.ofSeconds(1);
    private Duration sendTimeout = Duration.ofSeconds(10);
    private Duration maxPollInterval = Duration.ofMinutes(15);
    private String materialGoodsDirtyTopic = "material-goods-dirty-v1";
    private String materialAliasDirtyTopic = "material-alias-dirty-v1";
    private String retryOneMinuteTopic = "material-change-normalizer-retry-1m-v1";
    private String retryTenMinutesTopic = "material-change-normalizer-retry-10m-v1";
    private String retryOneHourTopic = "material-change-normalizer-retry-1h-v1";
    private String dlqTopic = "material-change-normalizer-dlq-v1";
    private Map<String, Source> sources = new LinkedHashMap<>();
    private DlqReplay dlqReplay = new DlqReplay();

    public List<String> rawTopics() {
        List<String> topics = new ArrayList<>();
        for (Map.Entry<String, Source> entry : sources.entrySet()) {
            for (CdcTable table : CdcTable.values()) {
                topics.add(rawTopic(entry.getValue(), table));
            }
        }
        return topics;
    }

    public CdcSourceContext resolveRawTopic(String topic) {
        for (Map.Entry<String, Source> entry : sources.entrySet()) {
            for (CdcTable table : CdcTable.values()) {
                if (rawTopic(entry.getValue(), table).equals(topic)) {
                    Source source = entry.getValue();
                    return new CdcSourceContext(entry.getKey(), source.database, source.routingKey, source.topicPrefix, table);
                }
            }
        }
        throw new PoisonCdcRecordException("Topic is not registered as a CDC source: " + topic);
    }

    private String rawTopic(Source source, CdcTable table) {
        return source.topicPrefix + "." + source.database + ".dbo." + table.getTableName();
    }

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public String getBootstrapServers() { return bootstrapServers; }
    public void setBootstrapServers(String bootstrapServers) { this.bootstrapServers = bootstrapServers; }
    public String getGroupId() { return groupId; }
    public void setGroupId(String groupId) { this.groupId = groupId; }
    public String getRetryGroupId() { return retryGroupId; }
    public void setRetryGroupId(String retryGroupId) { this.retryGroupId = retryGroupId; }
    public int getConcurrency() { return concurrency; }
    public void setConcurrency(int concurrency) { this.concurrency = concurrency; }
    public int getRetryConcurrency() { return retryConcurrency; }
    public void setRetryConcurrency(int retryConcurrency) { this.retryConcurrency = retryConcurrency; }
    public int getFanoutPageSize() { return fanoutPageSize; }
    public void setFanoutPageSize(int fanoutPageSize) { this.fanoutPageSize = fanoutPageSize; }
    public Duration getPollTimeout() { return pollTimeout; }
    public void setPollTimeout(Duration pollTimeout) { this.pollTimeout = pollTimeout; }
    public Duration getSendTimeout() { return sendTimeout; }
    public void setSendTimeout(Duration sendTimeout) { this.sendTimeout = sendTimeout; }
    public Duration getMaxPollInterval() { return maxPollInterval; }
    public void setMaxPollInterval(Duration maxPollInterval) { this.maxPollInterval = maxPollInterval; }
    public String getMaterialGoodsDirtyTopic() { return materialGoodsDirtyTopic; }
    public void setMaterialGoodsDirtyTopic(String value) { this.materialGoodsDirtyTopic = value; }
    public String getMaterialAliasDirtyTopic() { return materialAliasDirtyTopic; }
    public void setMaterialAliasDirtyTopic(String value) { this.materialAliasDirtyTopic = value; }
    public String getRetryOneMinuteTopic() { return retryOneMinuteTopic; }
    public void setRetryOneMinuteTopic(String value) { this.retryOneMinuteTopic = value; }
    public String getRetryTenMinutesTopic() { return retryTenMinutesTopic; }
    public void setRetryTenMinutesTopic(String value) { this.retryTenMinutesTopic = value; }
    public String getRetryOneHourTopic() { return retryOneHourTopic; }
    public void setRetryOneHourTopic(String value) { this.retryOneHourTopic = value; }
    public String getDlqTopic() { return dlqTopic; }
    public void setDlqTopic(String value) { this.dlqTopic = value; }
    public Map<String, Source> getSources() { return sources; }
    public void setSources(Map<String, Source> sources) { this.sources = sources; }
    public DlqReplay getDlqReplay() { return dlqReplay; }
    public void setDlqReplay(DlqReplay dlqReplay) { this.dlqReplay = dlqReplay; }

    public static class Source {
        private String database;
        private String routingKey;
        private List<String> routingKeys = new ArrayList<>();
        private String topicPrefix;

        public String getDatabase() { return database; }
        public void setDatabase(String database) { this.database = database; }
        public String getRoutingKey() { return routingKey; }
        public void setRoutingKey(String routingKey) { this.routingKey = routingKey; }
        public List<String> getRoutingKeys() { return routingKeys; }
        public void setRoutingKeys(List<String> routingKeys) { this.routingKeys = routingKeys == null ? new ArrayList<>() : routingKeys; }
        public String getTopicPrefix() { return topicPrefix; }
        public void setTopicPrefix(String topicPrefix) { this.topicPrefix = topicPrefix; }
    }

    public static class DlqReplay {
        private boolean enabled;
        private boolean execute;
        private String sourceId;
        private String topic;
        private Integer partition;
        private Long offset;
        private int maxMessages = 100;
        private Duration idleTimeout = Duration.ofSeconds(10);

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public boolean isExecute() { return execute; }
        public void setExecute(boolean execute) { this.execute = execute; }
        public String getSourceId() { return sourceId; }
        public void setSourceId(String sourceId) { this.sourceId = sourceId; }
        public String getTopic() { return topic; }
        public void setTopic(String topic) { this.topic = topic; }
        public Integer getPartition() { return partition; }
        public void setPartition(Integer partition) { this.partition = partition; }
        public Long getOffset() { return offset; }
        public void setOffset(Long offset) { this.offset = offset; }
        public int getMaxMessages() { return maxMessages; }
        public void setMaxMessages(int maxMessages) { this.maxMessages = maxMessages; }
        public Duration getIdleTimeout() { return idleTimeout; }
        public void setIdleTimeout(Duration idleTimeout) { this.idleTimeout = idleTimeout; }
    }
}
