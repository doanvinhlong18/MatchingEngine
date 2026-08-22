package vn.softdreams.materialmatchingservice.cdc;

public class DlqMessageV1 {
    private int schemaVersion = 1;
    private OriginalCdcRecordV1 original;
    private String category;
    private String errorClass;
    private String errorMessage;
    private int attempts;
    private long failedAt;

    public DlqMessageV1() {}

    public DlqMessageV1(
        OriginalCdcRecordV1 original,
        String category,
        String errorClass,
        String errorMessage,
        int attempts,
        long failedAt
    ) {
        this.original = original;
        this.category = category;
        this.errorClass = errorClass;
        this.errorMessage = errorMessage;
        this.attempts = attempts;
        this.failedAt = failedAt;
    }

    public int getSchemaVersion() { return schemaVersion; }
    public void setSchemaVersion(int schemaVersion) { this.schemaVersion = schemaVersion; }
    public OriginalCdcRecordV1 getOriginal() { return original; }
    public void setOriginal(OriginalCdcRecordV1 original) { this.original = original; }
    public String getCategory() { return category; }
    public void setCategory(String category) { this.category = category; }
    public String getErrorClass() { return errorClass; }
    public void setErrorClass(String errorClass) { this.errorClass = errorClass; }
    public String getErrorMessage() { return errorMessage; }
    public void setErrorMessage(String errorMessage) { this.errorMessage = errorMessage; }
    public int getAttempts() { return attempts; }
    public void setAttempts(int attempts) { this.attempts = attempts; }
    public long getFailedAt() { return failedAt; }
    public void setFailedAt(long failedAt) { this.failedAt = failedAt; }
}
