package vn.softdreams.materialmatchingservice.search;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import org.apache.http.ConnectionClosedException;
import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.context.EnvironmentAware;
import org.springframework.core.env.Environment;

/**
 * Turns an {@link ElasticsearchOperationException} thrown during startup into a short
 * "APPLICATION FAILED TO START" report instead of a long stack trace.
 * Registered in META-INF/spring.factories.
 */
public class ElasticsearchFailureAnalyzer extends AbstractFailureAnalyzer<ElasticsearchOperationException>
    implements EnvironmentAware {

    private static final String DEFAULT_ENDPOINT = "http://localhost:9200";

    private Environment environment;

    @Override
    public void setEnvironment(Environment environment) {
        this.environment = environment;
    }

    @Override
    protected FailureAnalysis analyze(Throwable rootFailure, ElasticsearchOperationException cause) {
        String endpoint = environment == null
            ? DEFAULT_ENDPOINT
            : environment.getProperty("material-matching.search.endpoint", DEFAULT_ENDPOINT);
        Throwable root = rootCause(cause);
        String rootText = root.getClass().getSimpleName() + (root.getMessage() == null ? "" : ": " + root.getMessage());
        int status = cause.getStatusCode();

        String description = String.format("%s%n%n    Elasticsearch: %s%n    HTTP status:   %s%n    Root cause:    %s",
            cause.getMessage(), endpoint, status == 0 ? "(no response)" : status, rootText);

        return new FailureAnalysis(description, action(root, status, endpoint), cause);
    }

    private static String action(Throwable root, int status, String endpoint) {
        if (root instanceof ConnectionClosedException || root instanceof ConnectException
            || root instanceof SocketTimeoutException) {
            return String.format("Elasticsearch is not reachable or still starting up.%n"
                + "  - Check it responds: curl %s%n"
                + "  - If the docker stack was just started, wait until the container is healthy, then restart the app.%n"
                + "  - Check 'material-matching.search.endpoint' (http vs https, host, port).", endpoint);
        }
        if (root instanceof UnknownHostException) {
            return "Host in 'material-matching.search.endpoint' cannot be resolved. Fix the endpoint configuration.";
        }
        if (status == 401 || status == 403) {
            return "Elasticsearch rejected the credentials. Check the username/password/API key configured for search.";
        }
        if (status >= 500) {
            return "Elasticsearch returned a server error. Check the Elasticsearch container logs and cluster health (GET /_cluster/health).";
        }
        return "Check the Elasticsearch logs and the request above. Run with --debug to see the full stack trace.";
    }

    private static Throwable rootCause(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        return current;
    }
}
