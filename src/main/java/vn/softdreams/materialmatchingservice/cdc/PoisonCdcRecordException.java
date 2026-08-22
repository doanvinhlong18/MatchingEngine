package vn.softdreams.materialmatchingservice.cdc;

public class PoisonCdcRecordException extends RuntimeException {
    public PoisonCdcRecordException(String message) {
        super(message);
    }

    public PoisonCdcRecordException(String message, Throwable cause) {
        super(message, cause);
    }
}
