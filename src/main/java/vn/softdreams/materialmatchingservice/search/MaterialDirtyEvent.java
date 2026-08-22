package vn.softdreams.materialmatchingservice.search;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

public class MaterialDirtyEvent {
    private final String sourceId;
    private final String database;
    private final UUID companyId;
    private final UUID materialGoodsId;
    private final Map<String, Object> sourcePosition;

    public MaterialDirtyEvent(String sourceId, String database, UUID companyId, UUID materialGoodsId, Map<String, Object> sourcePosition) {
        this.sourceId = sourceId;
        this.database = database;
        this.companyId = companyId;
        this.materialGoodsId = materialGoodsId;
        this.sourcePosition = sourcePosition == null ? new LinkedHashMap<>() : sourcePosition;
    }

    public String aggregateKey() { return sourceId + "|" + companyId + "|" + materialGoodsId; }
    public String getSourceId() { return sourceId; }
    public String getDatabase() { return database; }
    public UUID getCompanyId() { return companyId; }
    public UUID getMaterialGoodsId() { return materialGoodsId; }
    public Map<String, Object> getSourcePosition() { return sourcePosition; }
}
