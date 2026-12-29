package com.reservex;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@AutoConfigureRestTestClient
@Import(ReserveXApplicationTests.ProbeController.class)
class ReserveXApplicationTests {

    @Test
    void servesJsonThroughTheRunningServer(@Autowired RestTestClient client) {
        client.get().uri("/__test/application").exchange()
                .expectStatus().isOk()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_JSON)
                .expectBody().jsonPath("$.name").isEqualTo("reservex-api");
    }

    @Test
    void returnsNotFoundForAnUnknownRoute(@Autowired RestTestClient client) {
        client.get().uri("/__test/missing").exchange()
                .expectStatus().isNotFound();
    }

    // Imported only for this test, so the packaged API has no diagnostic route.
    @TestComponent
    @RestController
    static class ProbeController {

        @GetMapping("/__test/application")
        Map<String, String> application(@Value("${spring.application.name}") String name) {
            return Map.of("name", name);
        }
    }
}
