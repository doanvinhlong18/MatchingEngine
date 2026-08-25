package vn.softdreams.materialmatchingservice.search;

public class TeiEmbeddingException extends EmbeddingException {
    private final int statusCode;

    public TeiEmbeddingException(String message, int statusCode) {
        super(message);
        this.statusCode = statusCode;
    }

    public TeiEmbeddingException(String message, Throwable cause) {
        super(message, cause);
        this.statusCode = 0;
    }

    public int getStatusCode() { return statusCode; }

    public boolean isTransientFailure() {
        return statusCode == 0 || statusCode == 408 || statusCode == 429 || statusCode >= 500;
    }
}
