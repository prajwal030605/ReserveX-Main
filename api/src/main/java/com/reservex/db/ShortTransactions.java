package com.reservex.db;

import java.sql.SQLException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

import com.reservex.http.ApiFailure;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class ShortTransactions {
    private final TransactionTemplate transaction;
    private final JdbcTemplate db;

    ShortTransactions(PlatformTransactionManager manager, JdbcTemplate db) {
        this.db = db;
        transaction = new TransactionTemplate(manager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transaction.setTimeout(4);
    }

    public <T> T run(String busyCode, Supplier<T> command) {
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                return transaction.execute(tx -> {
                    db.execute("SET LOCAL lock_timeout = '600ms'");
                    db.execute("SET LOCAL statement_timeout = '2s'");
                    return command.get();
                });
            } catch (DataAccessException failure) {
                if (!retryable(failure)) throw failure;
                // Retry the whole command only after Spring has rolled back and returned the connection.
                if (attempt == 2) break;
                try {
                    Thread.sleep(ThreadLocalRandom.current().nextLong(15, 60));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        throw new ApiFailure(HttpStatus.SERVICE_UNAVAILABLE, busyCode,
                "The service is busy. Retry the same request shortly.");
    }

    private static boolean retryable(DataAccessException failure) {
        // Spring's generic translation can leave PostgreSQL lock_timeout as an uncategorized error.
        if (!(failure.getMostSpecificCause() instanceof SQLException sql)) return false;
        return "55P03".equals(sql.getSQLState())      // lock not available
                || "40P01".equals(sql.getSQLState())  // deadlock
                || "40001".equals(sql.getSQLState()); // serialization failure
    }
}
