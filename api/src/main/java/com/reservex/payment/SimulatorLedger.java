package com.reservex.payment;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;

import com.reservex.db.ShortTransactions;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

// The provider only knows operations. It cannot change holds, application payments or tickets.
@Component
class SimulatorLedger {
    enum Scenario { SUCCESS, FAILURE, TIMEOUT, DELAYED_SUCCESS, LATE_SUCCESS, DUPLICATE_SUCCESS }

    record Command(String key, String type, String reference, long amount, String currency, Timestamp deadline) {}
    record Entry(String key, String type, String reference, long amount, String currency,
                 Scenario scenario, String outcome) {}

    private final JdbcTemplate db;
    private final ShortTransactions transactions;

    SimulatorLedger(JdbcTemplate db, ShortTransactions transactions) {
        this.db = db;
        this.transactions = transactions;
    }

    Entry submit(Command command, Scenario scenario) {
        return transactions.run("SIMULATOR_BUSY", () -> {
            String outcome = switch (scenario) {
                case FAILURE -> "FAILED";
                case DELAYED_SUCCESS, LATE_SUCCESS -> "PENDING";
                // TIMEOUT captures successfully, but the caller loses the reply.
                default -> "SUCCEEDED";
            };
            db.update("""
                    INSERT INTO simulator_operations
                        (operation_key, operation_type, external_ref, amount_paise, currency,
                         scenario, outcome, ready_at, final_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?,
                        CASE ? WHEN 'DELAYED_SUCCESS' THEN statement_timestamp() + interval '3 seconds'
                               WHEN 'LATE_SUCCESS' THEN ?::timestamptz + interval '1 second'
                               ELSE statement_timestamp() END,
                        CASE WHEN ? <> 'PENDING' THEN statement_timestamp() END)
                    ON CONFLICT DO NOTHING
                    """, command.key(), command.type(), command.reference(), command.amount(), command.currency(),
                    scenario.name(), outcome, scenario.name(), command.deadline(), outcome);

            // Racing retries can collide on either unique index. Accept only an exact operation match.
            var saved = find(command.key()).orElseThrow(() ->
                    new IllegalArgumentException("Simulator reference already belongs to a different operation."));
            if (!saved.type().equals(command.type()) || !saved.reference().equals(command.reference())
                    || saved.amount() != command.amount() || !saved.currency().equals(command.currency())) {
                throw new IllegalArgumentException("Simulator key already belongs to a different operation.");
            }
            return saved;
        });
    }

    Entry lookup(String key) {
        return find(key).orElseThrow();
    }

    Optional<Entry> find(String key) {
        return db.query("SELECT * FROM simulator_operations WHERE operation_key = ?", this::entry, key)
                .stream().findFirst();
    }

    List<Entry> settleDue() {
        return transactions.run("SIMULATOR_BUSY", () -> db.query("""
                UPDATE simulator_operations SET outcome = 'SUCCEEDED', final_at = clock_timestamp(),
                    updated_at = clock_timestamp()
                WHERE id IN (
                    SELECT id FROM simulator_operations
                    WHERE outcome = 'PENDING' AND operation_type = 'CHARGE' AND ready_at <= statement_timestamp()
                    ORDER BY ready_at, id LIMIT 25 FOR UPDATE SKIP LOCKED
                ) RETURNING *
                """, this::entry));
    }

    private Entry entry(ResultSet rs, int row) throws SQLException {
        return new Entry(rs.getString("operation_key"), rs.getString("operation_type"),
                rs.getString("external_ref"), rs.getLong("amount_paise"), rs.getString("currency"),
                Scenario.valueOf(rs.getString("scenario")), rs.getString("outcome"));
    }
}
