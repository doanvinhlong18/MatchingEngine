package vn.softdreams.materialmatchingservice.cdc;

import com.fasterxml.jackson.databind.JsonNode;

public class RawCdcEvent {
    private final CdcOperation operation;
    private final JsonNode before;
    private final JsonNode after;
    private final String database;
    private final String table;
    private final String changeLsn;
    private final String commitLsn;
    private final String transactionId;
    private final long sourceTimestampMs;

    public RawCdcEvent(
        CdcOperation operation,
        JsonNode before,
        JsonNode after,
        String database,
        String table,
        String changeLsn,
        String commitLsn,
        String transactionId,
        long sourceTimestampMs
    ) {
        this.operation = operation;
        this.before = before;
        this.after = after;
        this.database = database;
        this.table = table;
        this.changeLsn = changeLsn;
        this.commitLsn = commitLsn;
        this.transactionId = transactionId;
        this.sourceTimestampMs = sourceTimestampMs;
    }

    public CdcOperation getOperation() { return operation; }
    public JsonNode getBefore() { return before; }
    public JsonNode getAfter() { return after; }
    public String getDatabase() { return database; }
    public String getTable() { return table; }
    public String getChangeLsn() { return changeLsn; }
    public String getCommitLsn() { return commitLsn; }
    public String getTransactionId() { return transactionId; }
    public long getSourceTimestampMs() { return sourceTimestampMs; }
}
