package vn.softdreams.materialmatchingservice.cdc;

public class CdcSourceContext {
    private final String sourceId;
    private final String database;
    private final String routingKey;
    private final String topicPrefix;
    private final CdcTable table;

    public CdcSourceContext(String sourceId, String database, String routingKey, String topicPrefix, CdcTable table) {
        this.sourceId = sourceId;
        this.database = database;
        this.routingKey = routingKey;
        this.topicPrefix = topicPrefix;
        this.table = table;
    }

    public String getSourceId() {
        return sourceId;
    }

    public String getDatabase() {
        return database;
    }

    public String getRoutingKey() {
        return routingKey;
    }

    public String getTopicPrefix() {
        return topicPrefix;
    }

    public CdcTable getTable() {
        return table;
    }
}
