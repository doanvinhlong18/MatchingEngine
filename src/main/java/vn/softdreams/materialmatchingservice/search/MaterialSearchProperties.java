package vn.softdreams.materialmatchingservice.search;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "material-matching.search")
public class MaterialSearchProperties {
    public enum Mode { LEGACY, SHADOW, HYBRID, ADAPTIVE }

    private boolean enabled;
    private Mode mode = Mode.LEGACY;
    private String endpoint = "http://localhost:9200";
    /** Elasticsearch API key (the base64 id:key value); takes precedence over basic auth. */
    private String apiKey;
    /** Basic-auth credentials for a secured local or remote Elasticsearch endpoint. */
    private String username;
    private String password;
    /** Optional PEM CA bundle for an HTTPS endpoint signed by a private CA. */
    private String caCertificate;
    private String physicalIndex = "material-goods-v1-000001";
    private String readAlias = "material-goods-read-v1";
    private String writeAlias = "material-goods-write-v1";
    private Duration connectTimeout = Duration.ofSeconds(2);
    private Duration socketTimeout = Duration.ofSeconds(10);
    private int lexicalCandidates = 50;
    /** Boost of the name-coverage clause (query terms mostly present in the name); 0 disables it. */
    private double lexicalCoverageBoost = 8d;
    /** Khop tung am tiet DUNG DAU (materialGoodsName.vi): "rọi" khong con ngang "rối". 0 tat. Can index co subfield (mapping moi). */
    private double lexicalAccentBoost = 2d;
    /** Khop tu ghep 2 am tiet ("ba rọi", "đậu hủ"): dung dau duoc tron diem, khong dau duoc mot nua. 0 tat. */
    private double lexicalBigramBoost = 4d;
    /** Tu ghep dau tien cua mo ta (tu chinh) xuat hien trong ten: dung dau tron diem, khong dau mot nua. 0 tat. */
    private double lexicalHeadBoost = 4d;
    private int vectorCandidates = 50;
    private int knnNumCandidates = 200;
    private int rrfK = 60;
    private final Embedding embedding = new Embedding();
    private final Attributes attributes = new Attributes();
    private final Reranker reranker = new Reranker();
    private final Indexer indexer = new Indexer();
    private final Reindex reindex = new Reindex();
    private final OnlineEvaluation onlineEvaluation = new OnlineEvaluation();
    private final Adaptive adaptive = new Adaptive();
    private final JointMatcher jointMatcher = new JointMatcher();

    public Adaptive getAdaptive() { return adaptive; }
    public JointMatcher getJointMatcher() { return jointMatcher; }

    public static class Adaptive {
        private String gatePolicyFile;
        private boolean historyLogEnabled;
        private boolean modelCodeRetrievalEnabled;
        private boolean requireRetrievalEvidence;
        private boolean rejectUnsafeModelFallback;
        private double minimumSelectProbability;
        private double minimumSelectMargin;
        public String getGatePolicyFile() { return gatePolicyFile; }
        public void setGatePolicyFile(String value) { gatePolicyFile = value; }
        public boolean isHistoryLogEnabled() { return historyLogEnabled; }
        public void setHistoryLogEnabled(boolean value) { historyLogEnabled = value; }
        public boolean isModelCodeRetrievalEnabled() { return modelCodeRetrievalEnabled; }
        public void setModelCodeRetrievalEnabled(boolean value) { modelCodeRetrievalEnabled = value; }
        public boolean isRequireRetrievalEvidence() { return requireRetrievalEvidence; }
        public void setRequireRetrievalEvidence(boolean value) { requireRetrievalEvidence = value; }
        public boolean isRejectUnsafeModelFallback() { return rejectUnsafeModelFallback; }
        public void setRejectUnsafeModelFallback(boolean value) { rejectUnsafeModelFallback = value; }
        public double getMinimumSelectProbability() { return minimumSelectProbability; }
        public void setMinimumSelectProbability(double value) { minimumSelectProbability = value; }
        public double getMinimumSelectMargin() { return minimumSelectMargin; }
        public void setMinimumSelectMargin(double value) { minimumSelectMargin = value; }
    }

    public static class JointMatcher extends Reranker {
        private int batchSize = 4;
        private Duration queueTimeout = Duration.ofMillis(100);
        private String checkpointSha256 = "666a27b3d48bffd3d9fc762b61579c76f818aafa5a13e043025d2790f708978c";
        public JointMatcher() {
            setEndpoint("http://localhost:8095");
            setModelId("mmbert-joint-full-epoch3");
            setConcurrency(1);
            setRequestTimeout(Duration.ofSeconds(10));
        }
        public int getBatchSize() { return batchSize; }
        public void setBatchSize(int value) { batchSize = value; }
        public Duration getQueueTimeout() { return queueTimeout; }
        public void setQueueTimeout(Duration value) { queueTimeout = value; }
        public String getCheckpointSha256() { return checkpointSha256; }
        public void setCheckpointSha256(String value) { checkpointSha256 = value; }
    }

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public Mode getMode() { return mode; }
    public void setMode(Mode mode) { this.mode = mode; }
    public String getEndpoint() { return endpoint; }
    public void setEndpoint(String endpoint) { this.endpoint = endpoint; }
    public String getApiKey() { return apiKey; }
    public void setApiKey(String apiKey) { this.apiKey = apiKey; }
    public String getUsername() { return username; }
    public void setUsername(String username) { this.username = username; }
    public String getPassword() { return password; }
    public void setPassword(String password) { this.password = password; }
    public String getCaCertificate() { return caCertificate; }
    public void setCaCertificate(String caCertificate) { this.caCertificate = caCertificate; }
    public String getPhysicalIndex() { return physicalIndex; }
    public void setPhysicalIndex(String physicalIndex) { this.physicalIndex = physicalIndex; }
    public String getReadAlias() { return readAlias; }
    public void setReadAlias(String readAlias) { this.readAlias = readAlias; }
    public String getWriteAlias() { return writeAlias; }
    public void setWriteAlias(String writeAlias) { this.writeAlias = writeAlias; }
    public Duration getConnectTimeout() { return connectTimeout; }
    public void setConnectTimeout(Duration connectTimeout) { this.connectTimeout = connectTimeout; }
    public Duration getSocketTimeout() { return socketTimeout; }
    public void setSocketTimeout(Duration socketTimeout) { this.socketTimeout = socketTimeout; }
    public int getLexicalCandidates() { return lexicalCandidates; }
    public void setLexicalCandidates(int lexicalCandidates) { this.lexicalCandidates = lexicalCandidates; }
    public double getLexicalCoverageBoost() { return lexicalCoverageBoost; }
    public void setLexicalCoverageBoost(double lexicalCoverageBoost) { this.lexicalCoverageBoost = lexicalCoverageBoost; }
    public double getLexicalAccentBoost() { return lexicalAccentBoost; }
    public void setLexicalAccentBoost(double lexicalAccentBoost) { this.lexicalAccentBoost = lexicalAccentBoost; }
    public double getLexicalBigramBoost() { return lexicalBigramBoost; }
    public void setLexicalBigramBoost(double lexicalBigramBoost) { this.lexicalBigramBoost = lexicalBigramBoost; }
    public double getLexicalHeadBoost() { return lexicalHeadBoost; }
    public void setLexicalHeadBoost(double lexicalHeadBoost) { this.lexicalHeadBoost = lexicalHeadBoost; }
    public int getVectorCandidates() { return vectorCandidates; }
    public void setVectorCandidates(int vectorCandidates) { this.vectorCandidates = vectorCandidates; }
    public int getKnnNumCandidates() { return knnNumCandidates; }
    public void setKnnNumCandidates(int knnNumCandidates) { this.knnNumCandidates = knnNumCandidates; }
    public int getRrfK() { return rrfK; }
    public void setRrfK(int rrfK) { this.rrfK = rrfK; }
    public Embedding getEmbedding() { return embedding; }
    public Attributes getAttributes() { return attributes; }
    public Reranker getReranker() { return reranker; }
    public Indexer getIndexer() { return indexer; }
    public Reindex getReindex() { return reindex; }
    public OnlineEvaluation getOnlineEvaluation() { return onlineEvaluation; }

    public static class OnlineEvaluation {
        private Mode controlMode = Mode.LEGACY;
        private Mode treatmentMode = Mode.HYBRID;
        public Mode getControlMode() { return controlMode; }
        public void setControlMode(Mode value) { controlMode = value; }
        public Mode getTreatmentMode() { return treatmentMode; }
        public void setTreatmentMode(Mode value) { treatmentMode = value; }
        private boolean enabled;
        private boolean killSwitch;
        private String experimentId = "semantic-online-v1";
        private List<String> companyAllowlist = new ArrayList<>();
        private int treatmentPercent = 50;
        private String hashSalt = "semantic-online-v1";
        private String hashKey;
        private String logDirectory = "logs";
        private int retentionDays = 30;
        private String maxFileSize = "100MB";
        private String totalSizeCap = "3GB";
        private String attributeRuleVersion = "v1";
        private long exposureCacheMaximumSize = 1_000_000L;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public boolean isKillSwitch() { return killSwitch; }
        public void setKillSwitch(boolean killSwitch) { this.killSwitch = killSwitch; }
        public String getExperimentId() { return experimentId; }
        public void setExperimentId(String experimentId) { this.experimentId = experimentId; }
        public List<String> getCompanyAllowlist() { return companyAllowlist; }
        public void setCompanyAllowlist(List<String> companyAllowlist) {
            this.companyAllowlist = companyAllowlist == null ? new ArrayList<>() : companyAllowlist;
        }
        public int getTreatmentPercent() { return treatmentPercent; }
        public void setTreatmentPercent(int treatmentPercent) { this.treatmentPercent = treatmentPercent; }
        public String getHashSalt() { return hashSalt; }
        public void setHashSalt(String hashSalt) { this.hashSalt = hashSalt; }
        public String getHashKey() { return hashKey; }
        public void setHashKey(String hashKey) { this.hashKey = hashKey; }
        public String getLogDirectory() { return logDirectory; }
        public void setLogDirectory(String logDirectory) { this.logDirectory = logDirectory; }
        public int getRetentionDays() { return retentionDays; }
        public void setRetentionDays(int retentionDays) { this.retentionDays = retentionDays; }
        public String getMaxFileSize() { return maxFileSize; }
        public void setMaxFileSize(String maxFileSize) { this.maxFileSize = maxFileSize; }
        public String getTotalSizeCap() { return totalSizeCap; }
        public void setTotalSizeCap(String totalSizeCap) { this.totalSizeCap = totalSizeCap; }
        public String getAttributeRuleVersion() { return attributeRuleVersion; }
        public void setAttributeRuleVersion(String attributeRuleVersion) { this.attributeRuleVersion = attributeRuleVersion; }
        public long getExposureCacheMaximumSize() { return exposureCacheMaximumSize; }
        public void setExposureCacheMaximumSize(long value) { this.exposureCacheMaximumSize = value; }
    }

    public static class Embedding {
        private boolean enabled;
        private String provider = "local-onnx";
        private String modelId = "intfloat/multilingual-e5-small@919cfbe11fbf4f1b9bb321007c46c14feaf84227";
        private String modelDirectory = "models/multilingual-e5-small/919cfbe11fbf4f1b9bb321007c46c14feaf84227";
        private String endpoint = "http://localhost:8093";
        private String authorizationToken;
        private Duration connectTimeout = Duration.ofSeconds(2);
        private Duration requestTimeout = Duration.ofSeconds(30);
        private int dimensions = 384;
        private int maxTokens = 128;
        private int batchSize = 32;
        private int concurrency = 2;
        private int intraOpThreads = Math.max(1, Runtime.getRuntime().availableProcessors() / 2);

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public String getProvider() { return provider; }
        public void setProvider(String provider) { this.provider = provider; }
        public String getModelId() { return modelId; }
        public void setModelId(String modelId) { this.modelId = modelId; }
        public String getModelDirectory() { return modelDirectory; }
        public void setModelDirectory(String modelDirectory) { this.modelDirectory = modelDirectory; }
        public String getEndpoint() { return endpoint; }
        public void setEndpoint(String endpoint) { this.endpoint = endpoint; }
        public String getAuthorizationToken() { return authorizationToken; }
        public void setAuthorizationToken(String authorizationToken) { this.authorizationToken = authorizationToken; }
        public Duration getConnectTimeout() { return connectTimeout; }
        public void setConnectTimeout(Duration connectTimeout) { this.connectTimeout = connectTimeout; }
        public Duration getRequestTimeout() { return requestTimeout; }
        public void setRequestTimeout(Duration requestTimeout) { this.requestTimeout = requestTimeout; }
        public int getDimensions() { return dimensions; }
        public void setDimensions(int dimensions) { this.dimensions = dimensions; }
        public int getMaxTokens() { return maxTokens; }
        public void setMaxTokens(int maxTokens) { this.maxTokens = maxTokens; }
        public int getBatchSize() { return batchSize; }
        public void setBatchSize(int batchSize) { this.batchSize = batchSize; }
        public int getConcurrency() { return concurrency; }
        public void setConcurrency(int concurrency) { this.concurrency = concurrency; }
        public int getIntraOpThreads() { return intraOpThreads; }
        public void setIntraOpThreads(int intraOpThreads) { this.intraOpThreads = intraOpThreads; }
    }

    public static class Attributes {
        private boolean enabled;
        private double softPenalty = 0.05d;
        private double maximumPenalty = 0.15d;
        /**
         * Phat cho xung dot cung (model/mau/kich thuoc...). Ung vien bi day xuong thay vi bi loai, de
         * mot ung vien dung loai hang nhung lech quy cach van con trong danh sach goi y va khong bao gio
         * nhuong cho ung vien khac loai chi vi trung quy cach. Gia tri < 0 = loai bo (hanh vi cu).
         */
        private double hardPenalty = 0.3d;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public double getSoftPenalty() { return softPenalty; }
        public void setSoftPenalty(double softPenalty) { this.softPenalty = softPenalty; }
        public double getMaximumPenalty() { return maximumPenalty; }
        public void setMaximumPenalty(double maximumPenalty) { this.maximumPenalty = maximumPenalty; }
        public double getHardPenalty() { return hardPenalty; }
        public void setHardPenalty(double hardPenalty) { this.hardPenalty = hardPenalty; }
    }

    public static class Reranker {
        private boolean enabled;
        private String endpoint = "http://localhost:8094";
        private String modelId = "Alibaba-NLP/gte-multilingual-reranker-base@8215cf04918ba6f7b6a62bb44238ce2953d8831c";
        private String authorizationToken;
        private Duration connectTimeout = Duration.ofSeconds(2);
        private Duration requestTimeout = Duration.ofSeconds(5);
        private int shortlistSize = 5;
        private int concurrency;
        private double ambiguityMargin = 0.01d;
        private int circuitWindowSize = 20;
        private int circuitMinimumCalls = 10;
        private double circuitFailureRateThreshold = 0.5d;
        private Duration circuitOpenDuration = Duration.ofSeconds(30);
        private int circuitHalfOpenCalls = 3;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public String getEndpoint() { return endpoint; }
        public void setEndpoint(String endpoint) { this.endpoint = endpoint; }
        public String getModelId() { return modelId; }
        public void setModelId(String modelId) { this.modelId = modelId; }
        public String getAuthorizationToken() { return authorizationToken; }
        public void setAuthorizationToken(String authorizationToken) { this.authorizationToken = authorizationToken; }
        public Duration getConnectTimeout() { return connectTimeout; }
        public void setConnectTimeout(Duration connectTimeout) { this.connectTimeout = connectTimeout; }
        public Duration getRequestTimeout() { return requestTimeout; }
        public void setRequestTimeout(Duration requestTimeout) { this.requestTimeout = requestTimeout; }
        public int getShortlistSize() { return shortlistSize; }
        public void setShortlistSize(int shortlistSize) { this.shortlistSize = shortlistSize; }
        public int getConcurrency() { return concurrency; }
        public void setConcurrency(int concurrency) { this.concurrency = concurrency; }
        public double getAmbiguityMargin() { return ambiguityMargin; }
        public void setAmbiguityMargin(double ambiguityMargin) { this.ambiguityMargin = ambiguityMargin; }
        public int getCircuitWindowSize() { return circuitWindowSize; }
        public void setCircuitWindowSize(int circuitWindowSize) { this.circuitWindowSize = circuitWindowSize; }
        public int getCircuitMinimumCalls() { return circuitMinimumCalls; }
        public void setCircuitMinimumCalls(int circuitMinimumCalls) { this.circuitMinimumCalls = circuitMinimumCalls; }
        public double getCircuitFailureRateThreshold() { return circuitFailureRateThreshold; }
        public void setCircuitFailureRateThreshold(double value) { this.circuitFailureRateThreshold = value; }
        public Duration getCircuitOpenDuration() { return circuitOpenDuration; }
        public void setCircuitOpenDuration(Duration circuitOpenDuration) { this.circuitOpenDuration = circuitOpenDuration; }
        public int getCircuitHalfOpenCalls() { return circuitHalfOpenCalls; }
        public void setCircuitHalfOpenCalls(int circuitHalfOpenCalls) { this.circuitHalfOpenCalls = circuitHalfOpenCalls; }
    }

    public static class Indexer {
        private boolean enabled;
        private boolean workersEnabled = true;
        private String bootstrapServers = "localhost:9092";
        private String groupId = "material-search-indexer-v1";
        private String retryGroupId = "material-search-indexer-retry-v1";
        private String dirtyTopic = "material-goods-dirty-v1";
        private String retryOneMinuteTopic = "material-goods-index-retry-1m-v1";
        private String retryTenMinutesTopic = "material-goods-index-retry-10m-v1";
        private String retryOneHourTopic = "material-goods-index-retry-1h-v1";
        private String dlqTopic = "material-goods-index-dlq-v1";
        private int concurrency = 6;
        private int retryConcurrency = 3;
        private int maxPollRecords = 100;
        private Duration pollTimeout = Duration.ofSeconds(1);
        private Duration sendTimeout = Duration.ofSeconds(10);
        private Duration maxPollInterval = Duration.ofMinutes(15);
        private final DlqReplay dlqReplay = new DlqReplay();

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public boolean isWorkersEnabled() { return workersEnabled; }
        public void setWorkersEnabled(boolean workersEnabled) { this.workersEnabled = workersEnabled; }
        public String getBootstrapServers() { return bootstrapServers; }
        public void setBootstrapServers(String bootstrapServers) { this.bootstrapServers = bootstrapServers; }
        public String getGroupId() { return groupId; }
        public void setGroupId(String groupId) { this.groupId = groupId; }
        public String getRetryGroupId() { return retryGroupId; }
        public void setRetryGroupId(String retryGroupId) { this.retryGroupId = retryGroupId; }
        public String getDirtyTopic() { return dirtyTopic; }
        public void setDirtyTopic(String dirtyTopic) { this.dirtyTopic = dirtyTopic; }
        public String getRetryOneMinuteTopic() { return retryOneMinuteTopic; }
        public void setRetryOneMinuteTopic(String value) { this.retryOneMinuteTopic = value; }
        public String getRetryTenMinutesTopic() { return retryTenMinutesTopic; }
        public void setRetryTenMinutesTopic(String value) { this.retryTenMinutesTopic = value; }
        public String getRetryOneHourTopic() { return retryOneHourTopic; }
        public void setRetryOneHourTopic(String value) { this.retryOneHourTopic = value; }
        public String getDlqTopic() { return dlqTopic; }
        public void setDlqTopic(String dlqTopic) { this.dlqTopic = dlqTopic; }
        public int getConcurrency() { return concurrency; }
        public void setConcurrency(int concurrency) { this.concurrency = concurrency; }
        public int getRetryConcurrency() { return retryConcurrency; }
        public void setRetryConcurrency(int retryConcurrency) { this.retryConcurrency = retryConcurrency; }
        public int getMaxPollRecords() { return maxPollRecords; }
        public void setMaxPollRecords(int maxPollRecords) { this.maxPollRecords = maxPollRecords; }
        public Duration getPollTimeout() { return pollTimeout; }
        public void setPollTimeout(Duration pollTimeout) { this.pollTimeout = pollTimeout; }
        public Duration getSendTimeout() { return sendTimeout; }
        public void setSendTimeout(Duration sendTimeout) { this.sendTimeout = sendTimeout; }
        public Duration getMaxPollInterval() { return maxPollInterval; }
        public void setMaxPollInterval(Duration maxPollInterval) { this.maxPollInterval = maxPollInterval; }
        public DlqReplay getDlqReplay() { return dlqReplay; }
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

    public static class Reindex {
        private boolean enabled;
        private boolean execute;
        private UUID companyId;
        private String sourceId;
        private int pageSize = 500;
        private Duration barrierTimeout = Duration.ofMinutes(30);
        private boolean exitAfterRun = true;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public boolean isExecute() { return execute; }
        public void setExecute(boolean execute) { this.execute = execute; }
        public UUID getCompanyId() { return companyId; }
        public void setCompanyId(UUID companyId) { this.companyId = companyId; }
        public String getSourceId() { return sourceId; }
        public void setSourceId(String sourceId) { this.sourceId = sourceId; }
        public int getPageSize() { return pageSize; }
        public void setPageSize(int pageSize) { this.pageSize = pageSize; }
        public Duration getBarrierTimeout() { return barrierTimeout; }
        public void setBarrierTimeout(Duration barrierTimeout) { this.barrierTimeout = barrierTimeout; }
        public boolean isExitAfterRun() { return exitAfterRun; }
        public void setExitAfterRun(boolean exitAfterRun) { this.exitAfterRun = exitAfterRun; }
    }
}
