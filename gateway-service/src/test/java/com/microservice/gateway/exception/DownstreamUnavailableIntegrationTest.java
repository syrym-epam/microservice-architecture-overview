package com.microservice.gateway.exception;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.cloud.gateway.server.webflux.routes[0].id=song-route",
                "spring.cloud.gateway.server.webflux.routes[0].uri=http://localhost:1",
                "spring.cloud.gateway.server.webflux.routes[0].predicates[0]=Path=/songs/**"
        })
@AutoConfigureWebTestClient
class DownstreamUnavailableIntegrationTest {

    @Autowired
    private WebTestClient webTestClient;

    @Test
    void unreachableDownstream_returnsStandard503() {
        webTestClient.get().uri("/songs/1")
                .exchange()
                .expectStatus().isEqualTo(503)
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_JSON)
                .expectBody()
                .jsonPath("$.errorCode").isEqualTo("503")
                .jsonPath("$.errorMessage").isEqualTo("Service 'localhost' is currently unavailable. Please try again later.");
    }

    @Test
    void unknownPath_returnsStandard404() {
        webTestClient.get().uri("/nothing-here")
                .exchange()
                .expectStatus().isNotFound()
                .expectBody()
                .jsonPath("$.errorCode").isEqualTo("404");
    }
}
