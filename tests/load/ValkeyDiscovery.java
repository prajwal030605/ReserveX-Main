package com.reservex.catalog;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;

import jakarta.annotation.PreDestroy;
import org.apache.commons.pool2.impl.GenericObjectPoolConfig;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import redis.clients.jedis.Connection;
import redis.clients.jedis.DefaultJedisClientConfig;
import redis.clients.jedis.RedisClient;
import redis.clients.jedis.exceptions.JedisException;
import redis.clients.jedis.params.SetParams;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

// Compiled only by the benchmark driver. The installed application has no Valkey client.
@Service
@Primary
@ConditionalOnProperty(name = "reservex.benchmark.valkey", havingValue = "true")
final class ValkeyDiscovery extends Discovery {
    private record Key(UUID id, long version) {
        String name() {
            return "reservex:public:event:" + id + ":" + version;
        }
    }
    private record Copy(Key key, String title, String slug, String category, String description) {
        boolean validFor(Key expected) {
            return expected.equals(key) && title != null && slug != null && category != null && description != null;
        }
    }
    private record Live(Key key, Performance show, Long offer) {}

    private final NamedParameterJdbcTemplate db;
    private final ObjectMapper json;
    private final RedisClient client;

    ValkeyDiscovery(NamedParameterJdbcTemplate db, ObjectMapper json) {
        super(db);
        this.db = db;
        this.json = json;
        var pool = new GenericObjectPoolConfig<Connection>();
        pool.setMaxTotal(8);
        pool.setMaxWait(Duration.ofMillis(100));
        client = RedisClient.builder().hostAndPort("127.0.0.1", 16379).poolConfig(pool)
                .clientConfig(DefaultJedisClientConfig.builder().timeoutMillis(150).build()).build();
    }

    @Override
    List<Row> read(String query, MapSqlParameterSource params) {
        // PostgreSQL always selects the page, including visibility, prices, counts and the sales clock.
        var live = db.query(query.formatted("e.version"), params, (rs, n) -> new Live(
                new Key(rs.getObject("id", UUID.class), rs.getLong("version")),
                performance(rs), rs.getObject("offer", Long.class)));
        if (live.isEmpty()) return List.of();

        var keys = live.stream().map(Live::key).distinct().toList();
        var copies = new HashMap<Key, Copy>();
        try {
            var values = client.mget(keys.stream().map(Key::name).toArray(String[]::new));
            for (int i = 0; i < keys.size(); i++) {
                if (values.get(i) == null) continue;
                var copy = json.readValue(values.get(i), Copy.class);
                if (copy != null && copy.validFor(keys.get(i))) copies.put(copy.key(), copy);
            }

            var missing = keys.stream().filter(k -> !copies.containsKey(k)).map(Key::id).toList();
            if (!missing.isEmpty()) {
                var rows = db.query("""
                        SELECT id, version, title, slug, category, description
                        FROM events WHERE status = 'APPROVED' AND id IN (:ids)
                        """, new MapSqlParameterSource("ids", missing), (rs, n) -> new Copy(
                        new Key(rs.getObject("id", UUID.class), rs.getLong("version")), rs.getString("title"),
                        rs.getString("slug"), rs.getString("category"), rs.getString("description")));
                // If publication changed mid-read, fetch one new consistent snapshot instead.
                for (var row : rows) copies.put(row.key(), row);
                if (!copies.keySet().containsAll(keys)) return super.read(query, params);
                for (var row : rows) {
                    client.set(row.key().name(), json.writeValueAsString(row), SetParams.setParams().ex(60));
                }
            }
        } catch (JedisException | JacksonException unavailable) {
            return super.read(query, params);
        }

        return live.stream().map(item -> {
            var copy = copies.get(item.key());
            return new Row(item.key().id(), copy.title(), copy.slug(), copy.category(), copy.description(),
                    item.show(), item.offer());
        }).toList();
    }

    @PreDestroy
    void close() {
        client.close();
    }
}
