package com.innowise.apigateway;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.when;

/**
 * The order route is verified end-to-end: the gateway must reject an anonymous
 * request itself and forward an authenticated one to ORDER_SERVICE_URL without
 * rewriting the path.
 * <p>
 * The downstream service is replaced with a JDK HttpServer (no extra test
 * dependency); the JWT decoder is mocked so no Keycloak is needed.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureWebTestClient
class OrderRouteTest {

    private static final String TOKEN = "test-token";
    private static final AtomicReference<String> LAST_PATH = new AtomicReference<>();
    private static final HttpServer DOWNSTREAM = startDownstream();

    @MockitoBean
    private ReactiveJwtDecoder jwtDecoder;

    @Autowired
    private WebTestClient client;

    @DynamicPropertySource
    static void stubDownstreamAndSecrets(DynamicPropertyRegistry registry) {
        registry.add("ORDER_SERVICE_URL",
                () -> "http://localhost:" + DOWNSTREAM.getAddress().getPort());
        registry.add("keycloak.admin.client-secret", () -> "test-client-secret");
        registry.add("user-service.internal-api-key", () -> "test-internal-key");
    }

    @AfterAll
    static void stopDownstream() {
        DOWNSTREAM.stop(0);
    }

    @BeforeEach
    void resetDownstream() {
        LAST_PATH.set(null);
    }

    @Test
    void orders_withoutJwt_areRejectedBeforeRouting() {
        client.get().uri("/api/orders/abc")
                .exchange()
                .expectStatus().isUnauthorized();

        assertNull(LAST_PATH.get(), "an anonymous request must not reach orderService");
    }

    @Test
    void orders_withJwt_areForwardedWithTheOriginalPath() {
        when(jwtDecoder.decode(TOKEN)).thenReturn(Mono.just(validJwt()));

        client.get().uri("/api/orders/abc")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TOKEN)
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.path").isEqualTo("/api/orders/abc");

        assertEquals("/api/orders/abc", LAST_PATH.get());
    }

    @Test
    void orderSubresources_areForwardedToo() {
        when(jwtDecoder.decode(TOKEN)).thenReturn(Mono.just(validJwt()));

        client.get().uri("/api/orders/by-user/00000000-0000-0000-0000-000000000001")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TOKEN)
                .exchange()
                .expectStatus().isOk();

        assertEquals("/api/orders/by-user/00000000-0000-0000-0000-000000000001",
                LAST_PATH.get());
    }

    private static Jwt validJwt() {
        Instant now = Instant.now();
        return Jwt.withTokenValue(TOKEN)
                .header("alg", "none")
                .claim("sub", "test-user")
                .claim("email", "john@example.com")
                .issuedAt(now)
                .expiresAt(now.plusSeconds(60))
                .build();
    }

    private static HttpServer startDownstream() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.createContext("/", exchange -> {
                String path = exchange.getRequestURI().getPath();
                LAST_PATH.set(path);
                byte[] body = ("{\"path\":\"" + path + "\"}").getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add(HttpHeaders.CONTENT_TYPE, "application/json");
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            });
            server.start();
            return server;
        } catch (IOException ex) {
            throw new IllegalStateException("Cannot start the orderService stub", ex);
        }
    }
}
