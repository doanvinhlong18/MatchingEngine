package vn.softdreams.materialmatchingservice.search;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import org.springframework.stereotype.Component;
import vn.softdreams.materialmatchingservice.cdc.CdcFailureClassifier;

@Component
public class SearchFailureClassifier {
    private final CdcFailureClassifier databaseClassifier;

    public SearchFailureClassifier(CdcFailureClassifier databaseClassifier) { this.databaseClassifier = databaseClassifier; }

    public boolean isTransient(Throwable error) {
        if (databaseClassifier.isTransient(error)) { return true; }
        Throwable current = error;
        while (current != null) {
            if (current instanceof ElasticsearchOperationException) {
                return ((ElasticsearchOperationException) current).isTransientFailure();
            }
            if (current instanceof TeiEmbeddingException) {
                return ((TeiEmbeddingException) current).isTransientFailure();
            }
            if (current instanceof ConnectException || current instanceof SocketTimeoutException || current instanceof IOException) { return true; }
            current = current.getCause();
        }
        return false;
    }
}
