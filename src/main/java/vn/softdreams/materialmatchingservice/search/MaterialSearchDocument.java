package vn.softdreams.materialmatchingservice.search;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@JsonInclude(JsonInclude.Include.NON_NULL)
public class MaterialSearchDocument {
    private String documentId;
    private String sourceId;
    private String database;
    private String companyId;
    private String materialGoodsId;
    private boolean isActive;
    private boolean tombstone;
    private String materialGoodsCode;
    private String materialGoodsName;
    private Integer materialGoodsType;
    private String normalizedCode;
    private String normalizedName;
    private String searchText;
    private String semanticText;
    private String repositoryId;
    private String reponsitoryAccount;
    private String revenueAccount;
    private String expenseAccount;
    private List<MaterialSearchUnit> units = new ArrayList<>();
    private String embeddingModelId;
    private float[] embedding;
    private Map<String, Object> sourcePosition = new LinkedHashMap<>();
    private String indexTopic;
    private int indexPartition;
    private long indexOffset;
    private long indexedAt;

    public MaterialSearchDocument() {}

    public static String documentId(String sourceId, String companyId, String materialGoodsId) {
        return sourceId + "|" + companyId + "|" + materialGoodsId;
    }

    public String routing() { return sourceId + "|" + companyId; }
    public String getDocumentId() { return documentId; }
    public void setDocumentId(String documentId) { this.documentId = documentId; }
    public String getSourceId() { return sourceId; }
    public void setSourceId(String sourceId) { this.sourceId = sourceId; }
    public String getDatabase() { return database; }
    public void setDatabase(String database) { this.database = database; }
    public String getCompanyId() { return companyId; }
    public void setCompanyId(String companyId) { this.companyId = companyId; }
    public String getMaterialGoodsId() { return materialGoodsId; }
    public void setMaterialGoodsId(String materialGoodsId) { this.materialGoodsId = materialGoodsId; }
    @JsonProperty("isActive")
    public boolean isActive() { return isActive; }
    @JsonProperty("isActive")
    public void setActive(boolean active) { isActive = active; }
    public boolean isTombstone() { return tombstone; }
    public void setTombstone(boolean tombstone) { this.tombstone = tombstone; }
    public String getMaterialGoodsCode() { return materialGoodsCode; }
    public void setMaterialGoodsCode(String materialGoodsCode) { this.materialGoodsCode = materialGoodsCode; }
    public String getMaterialGoodsName() { return materialGoodsName; }
    public void setMaterialGoodsName(String materialGoodsName) { this.materialGoodsName = materialGoodsName; }
    public Integer getMaterialGoodsType() { return materialGoodsType; }
    public void setMaterialGoodsType(Integer materialGoodsType) { this.materialGoodsType = materialGoodsType; }
    public String getNormalizedCode() { return normalizedCode; }
    public void setNormalizedCode(String normalizedCode) { this.normalizedCode = normalizedCode; }
    public String getNormalizedName() { return normalizedName; }
    public void setNormalizedName(String normalizedName) { this.normalizedName = normalizedName; }
    public String getSearchText() { return searchText; }
    public void setSearchText(String searchText) { this.searchText = searchText; }
    public String getSemanticText() { return semanticText; }
    public void setSemanticText(String semanticText) { this.semanticText = semanticText; }
    public String getRepositoryId() { return repositoryId; }
    public void setRepositoryId(String repositoryId) { this.repositoryId = repositoryId; }
    public String getReponsitoryAccount() { return reponsitoryAccount; }
    public void setReponsitoryAccount(String reponsitoryAccount) { this.reponsitoryAccount = reponsitoryAccount; }
    public String getRevenueAccount() { return revenueAccount; }
    public void setRevenueAccount(String revenueAccount) { this.revenueAccount = revenueAccount; }
    public String getExpenseAccount() { return expenseAccount; }
    public void setExpenseAccount(String expenseAccount) { this.expenseAccount = expenseAccount; }
    public List<MaterialSearchUnit> getUnits() { return units; }
    public void setUnits(List<MaterialSearchUnit> units) { this.units = units == null ? new ArrayList<>() : units; }
    public String getEmbeddingModelId() { return embeddingModelId; }
    public void setEmbeddingModelId(String embeddingModelId) { this.embeddingModelId = embeddingModelId; }
    public float[] getEmbedding() { return embedding; }
    public void setEmbedding(float[] embedding) { this.embedding = embedding; }
    public Map<String, Object> getSourcePosition() { return sourcePosition; }
    public void setSourcePosition(Map<String, Object> sourcePosition) { this.sourcePosition = sourcePosition; }
    public String getIndexTopic() { return indexTopic; }
    public void setIndexTopic(String indexTopic) { this.indexTopic = indexTopic; }
    public int getIndexPartition() { return indexPartition; }
    public void setIndexPartition(int indexPartition) { this.indexPartition = indexPartition; }
    public long getIndexOffset() { return indexOffset; }
    public void setIndexOffset(long indexOffset) { this.indexOffset = indexOffset; }
    public long getIndexedAt() { return indexedAt; }
    public void setIndexedAt(long indexedAt) { this.indexedAt = indexedAt; }
}
