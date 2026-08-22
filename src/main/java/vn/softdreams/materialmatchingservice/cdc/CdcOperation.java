package vn.softdreams.materialmatchingservice.cdc;

public enum CdcOperation {
    CREATE("c"),
    UPDATE("u"),
    DELETE("d"),
    READ("r");

    private final String code;

    CdcOperation(String code) {
        this.code = code;
    }

    public String getCode() {
        return code;
    }

    public static CdcOperation fromCode(String code) {
        for (CdcOperation operation : values()) {
            if (operation.code.equals(code)) {
                return operation;
            }
        }
        throw new PoisonCdcRecordException("Unsupported CDC operation: " + code);
    }
}
