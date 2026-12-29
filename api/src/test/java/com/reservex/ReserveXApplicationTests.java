package com.reservex;

import java.sql.SQLException;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.client.RestTestClient;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.datasource.hikari.maximum-pool-size=1")
@ActiveProfiles("test")
@AutoConfigureRestTestClient
class ReserveXApplicationTests {

    private static final String HEALTH = "/api/v1/health";

    @Autowired
    RestTestClient client;

    @Test
    void reportsReadyWhenPostgresAnswers() {
        assertReady();
    }

    @Test
    void reportsUnavailableAndRecoversWhenTheConnectionIsReleased(@Autowired DataSource pool)
            throws SQLException {
        // Occupy the only test connection without stopping another developer's database.
        try (var held = pool.getConnection()) {
            client.get().uri(HEALTH).exchange()
                    .expectStatus().isEqualTo(HttpStatus.SERVICE_UNAVAILABLE)
                    .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                    .expectHeader().valueEquals(HttpHeaders.CACHE_CONTROL, "no-store")
                    .expectHeader().valueEquals(HttpHeaders.RETRY_AFTER, "5")
                    .expectBody()
                    .jsonPath("$.status").isEqualTo(503)
                    .jsonPath("$.code").isEqualTo("DATABASE_UNAVAILABLE")
                    .jsonPath("$.title").isEqualTo("Service Unavailable")
                    .jsonPath("$.detail").isEqualTo("Database unavailable. Try again in a few seconds.")
                    .jsonPath("$.requestId").isNotEmpty()
                    .jsonPath("$.trace").doesNotExist()
                    .jsonPath("$.exception").doesNotExist();
        }
        assertReady();
    }

    @Test
    void rejectsWritesToTheHealthEndpoint() {
        client.post().uri(HEALTH).exchange()
                .expectStatus().isEqualTo(HttpStatus.METHOD_NOT_ALLOWED);
    }

    @Test
    void returnsNotFoundForAnUnknownRoute() {
        client.get().uri("/__test/missing").exchange()
                .expectStatus().isNotFound();
    }

    private void assertReady() {
        client.get().uri(HEALTH).exchange()
                .expectStatus().isOk()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_JSON)
                .expectHeader().valueEquals(HttpHeaders.CACHE_CONTROL, "no-store")
                .expectHeader().doesNotExist(HttpHeaders.RETRY_AFTER)
                .expectBody().json("""
                        {"status":"UP","database":"UP"}
                        """, JsonCompareMode.STRICT);
    }
}
