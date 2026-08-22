package vn.softdreams.materialmatchingservice.cdc;

public class SourcePositionV1 {
    private final String changeLsn;
    private final String commitLsn;
    private final String transactionId;
    private final long sourceTimestampMs;
    private final String rawTopic;
    private final int rawPartition;
    private final long rawOffset;

    public SourcePositionV1(
        String changeLsn,
        String commitLsn,
        String transactionId,
        long sourceTimestampMs,
        String rawTopic,
        int rawPartition,
        long rawOffset
    ) {
        this.changeLsn = changeLsn;
        this.commitLsn = commitLsn;
        this.transactionId = transactionId;
        this.sourceTimestampMs = sourceTimestampMs;
        this.rawTopic = rawTopic;
        this.rawPartition = rawPartition;
        this.rawOffset = rawOffset;
    }

    public String getChangeLsn() { return changeLsn; }
    public String getCommitLsn() { return commitLsn; }
    public String getTransactionId() { return transactionId; }
    public long getSourceTimestampMs() { return sourceTimestampMs; }
    public String getRawTopic() { return rawTopic; }
    public int getRawPartition() { return rawPartition; }
    public long getRawOffset() { return rawOffset; }
}
