package vn.softdreams.materialmatchingservice.cdc;

public class RetryMessageV1 {
    private int schemaVersion = 1;
    private OriginalCdcRecordV1 original;
    private int attempt;
    private long firstFailureAt;
    private long nextAttemptAt;
    private String errorClass;
    private String errorMessage;
    private String replayId;

    public RetryMessageV1() {}

    public RetryMessageV1(
        OriginalCdcRecordV1 original,
        int attempt,
        long firstFailureAt,
        long nextAttemptAt,
        String errorClass,
        String errorMessage,
        String replayId
    ) {
        this.original = original;
        this.attempt = attempt;
        this.firstFailureAt = firstFailureAt;
        this.nextAttemptAt = nextAttemptAt;
        this.errorClass = errorClass;
        this.errorMessage = errorMessage;
        this.replayId = replayId;
    }

    public int getSchemaVersion() { return schemaVersion; }
    public void setSchemaVersion(int schemaVersion) { this.schemaVersion = schemaVersion; }
    public OriginalCdcRecordV1 getOriginal() { return original; }
    public void setOriginal(OriginalCdcRecordV1 original) { this.original = original; }
    public int getAttempt() { return attempt; }
    public void setAttempt(int attempt) { this.attempt = attempt; }
    public long getFirstFailureAt() { return firstFailureAt; }
    public void setFirstFailureAt(long firstFailureAt) { this.firstFailureAt = firstFailureAt; }
    public long getNextAttemptAt() { return nextAttemptAt; }
    public void setNextAttemptAt(long nextAttemptAt) { this.nextAttemptAt = nextAttemptAt; }
    public String getErrorClass() { return errorClass; }
    public void setErrorClass(String errorClass) { this.errorClass = errorClass; }
    public String getErrorMessage() { return errorMessage; }
    public void setErrorMessage(String errorMessage) { this.errorMessage = errorMessage; }
    public String getReplayId() { return replayId; }
    public void setReplayId(String replayId) { this.replayId = replayId; }
}
