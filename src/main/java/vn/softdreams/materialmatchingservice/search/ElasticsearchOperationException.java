package vn.softdreams.materialmatchingservice.search;

public class ElasticsearchOperationException extends RuntimeException {
    private final int statusCode;

    public ElasticsearchOperationException(String message, int statusCode) {
        super(message);
        this.statusCode = statusCode;
    }

    public ElasticsearchOperationException(String message, int statusCode, Throwable cause) {
        super(message, cause);
        this.statusCode = statusCode;
    }

    public int getStatusCode() { return statusCode; }
    public boolean isTransientFailure() { return statusCode == 0 || statusCode == 408 || statusCode == 429 || statusCode >= 500; }
}
