package vn.softdreams.materialmatchingservice.cdc;

public class DirtyEventV1 {
    private final int schemaVersion = 1;
    private final String eventId;
    private final String eventType;
    private final String sourceId;
    private final String database;
    private final String sourceTable;
    private final String operation;
    private final String reason;
    private final String companyId;
    private final String materialGoodsId;
    private final String aliasId;
    private final String aliasScope;
    private final String alias;
    private final SourcePositionV1 sourcePosition;

    public DirtyEventV1(
        String eventId,
        String eventType,
        String sourceId,
        String database,
        String sourceTable,
        String operation,
        String reason,
        String companyId,
        String materialGoodsId,
        String aliasId,
        String aliasScope,
        String alias,
        SourcePositionV1 sourcePosition
    ) {
        this.eventId = eventId;
        this.eventType = eventType;
        this.sourceId = sourceId;
        this.database = database;
        this.sourceTable = sourceTable;
        this.operation = operation;
        this.reason = reason;
        this.companyId = companyId;
        this.materialGoodsId = materialGoodsId;
        this.aliasId = aliasId;
        this.aliasScope = aliasScope;
        this.alias = alias;
        this.sourcePosition = sourcePosition;
    }

    public int getSchemaVersion() { return schemaVersion; }
    public String getEventId() { return eventId; }
    public String getEventType() { return eventType; }
    public String getSourceId() { return sourceId; }
    public String getDatabase() { return database; }
    public String getSourceTable() { return sourceTable; }
    public String getOperation() { return operation; }
    public String getReason() { return reason; }
    public String getCompanyId() { return companyId; }
    public String getMaterialGoodsId() { return materialGoodsId; }
    public String getAliasId() { return aliasId; }
    public String getAliasScope() { return aliasScope; }
    public String getAlias() { return alias; }
    public SourcePositionV1 getSourcePosition() { return sourcePosition; }
}
