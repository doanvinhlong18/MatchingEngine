package vn.softdreams.materialmatchingservice.cdc;

import java.sql.SQLRecoverableException;
import java.sql.SQLTransientException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.stereotype.Component;

@Component
public class CdcFailureClassifier {
    public boolean isTransient(Throwable error) {
        Throwable current = error;
        while (current != null) {
            if (
                current instanceof TransientDataAccessException ||
                current instanceof RecoverableDataAccessException ||
                current instanceof CannotGetJdbcConnectionException ||
                current instanceof QueryTimeoutException ||
                current instanceof SQLTransientException ||
                current instanceof SQLRecoverableException
            ) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }
}
