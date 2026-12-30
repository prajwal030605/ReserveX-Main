import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import com.reservex.ReserveXApplication;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.metrics.IMetricsTracker;
import org.springframework.boot.SpringApplication;

// Launched only from the benchmark classpath. No new API route or management port.
public final class PoolProbe implements IMetricsTracker {
    private final List<Long> samples = new ArrayList<>();
    private int timeouts;

    @Override
    public synchronized void recordConnectionAcquiredNanos(long nanos) {
        samples.add(nanos);
    }

    @Override
    public synchronized void recordConnectionTimeout() {
        timeouts++;
    }

    private double millis(double quantile) {
        if (samples.isEmpty()) throw new IllegalStateException("No pool observations");
        return samples.get((int) Math.ceil(samples.size() * quantile) - 1) / 1_000_000.0;
    }

    private synchronized void command(String line) {
        switch (line) {
            case "RESET" -> {
                samples.clear();
                timeouts = 0;
                System.out.println("PROBE RESET");
            }
            case "CPU" -> System.out.println("PROBE " + ProcessHandle.current().info()
                    .totalCpuDuration().orElseThrow().toNanos());
            case "REPORT" -> {
                Collections.sort(samples);
                System.out.printf(Locale.ROOT,
                        "PROBE {\"acquisitions\":%d,\"timeouts\":%d,\"p50_ms\":%.6f,"
                        + "\"p95_ms\":%.6f,\"p99_ms\":%.6f,\"max_ms\":%.6f}%n",
                        samples.size(), timeouts, millis(.50), millis(.95), millis(.99), millis(1));
            }
            default -> throw new IllegalArgumentException("Unknown measurement command");
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1 || !args[0].matches("reservex_m7a_[a-z0-9]{8}")) {
            throw new IllegalArgumentException("Use a disposable M7A database");
        }
        String url = "jdbc:postgresql://127.0.0.1:15432/" + args[0] + "?currentSchema=reservex";
        try (var app = SpringApplication.run(ReserveXApplication.class,
                // Hikari accepts one tracker. This isolated runner measures each trial itself.
                "--spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.metrics.DataSourcePoolMetricsAutoConfiguration",
                "--server.address=127.0.0.1", "--server.port=8081", "--spring.profiles.active=local",
                "--reservex.allowed-origins=http://127.0.0.1:8081", "--spring.datasource.url=" + url)) {
            var pool = app.getBean(HikariDataSource.class);
            var probe = new PoolProbe();
            pool.setMetricsTrackerFactory((name, stats) -> probe);
            System.out.println("PROBE READY " + pool.getMaximumPoolSize());
            var commands = new BufferedReader(new InputStreamReader(System.in));
            for (String line; (line = commands.readLine()) != null;) probe.command(line);
        }
    }
}
