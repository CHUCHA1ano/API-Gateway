package com.innowise.apigateway;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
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
 * Verifies the gateway's own contract, not just that a request "goes somewhere":
 * every route forwards to the right downstream with the original path, the
 * {@code Authorization} header reaches the downstream service, login is rewritten
 * to the Keycloak token endpoint, and the internal docs proxy is no longer public.
 * <p>
 * The downstream services are replaced with a single JDK {@code HttpServer}; the JWT
 * decoder is mocked, so no Keycloak is needed.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureWebTestClient
class RouteContractTest {

    private static final String TOKEN = "test-token";

    private static final AtomicReference<String> LAST_PATH = new AtomicReference<>();
    private static final AtomicReference<String> LAST_AUTHORIZATION = new AtomicReference<>();
    private static final HttpServer DOWNSTREAM = startDownstream();

    @MockitoBean
    private ReactiveJwtDecoder jwtDecoder;

    @Autowired
    private WebTestClient client;

    @DynamicPropertySource
    static void stubDownstreamAndSecrets(DynamicPropertyRegistry registry) {
        String url = "http://localhost:" + DOWNSTREAM.getAddress().getPort();
        registry.add("KEYCLOAK_ADMIN_URL", () -> url);
        registry.add("USER_SERVICE_URL", () -> url);
        registry.add("ORDER_SERVICE_URL", () -> url);
        registry.add("PAYMENT_SERVICE_URL", () -> url);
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
        LAST_AUTHORIZATION.set(null);
        when(jwtDecoder.decode(TOKEN)).thenReturn(Mono.just(validJwt()));
    }

    @Test
    void users_areForwardedToTheUserServiceWithJwt() {
        assertForwarded("/api/users/abc", "/api/users/abc");
    }

    @Test
    void cards_areForwardedToTheUserServiceWithJwt() {
        assertForwarded("/api/cards/abc", "/api/cards/abc");
    }

    @Test
    void orders_areForwardedToTheOrderServiceWithJwt() {
        assertForwarded("/api/orders/abc", "/api/orders/abc");
    }

    @Test
    void orderItems_areForwardedToTheOrderServiceWithJwt() {
        assertForwarded("/api/items/abc", "/api/items/abc");
    }

    @Test
    void payments_areForwardedToThePaymentServiceWithJwt() {
        assertForwarded("/api/payments/abc", "/api/payments/abc");
    }

    @Test
    void login_isRewrittenToTheKeycloakTokenEndpoint() {
        client.post().uri("/api/auth/login")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .bodyValue("grant_type=password&username=john&password=secret")
                .exchange()
                .expectStatus().isOk();

        assertEquals("/realms/jacapp/protocol/openid-connect/token", LAST_PATH.get());
        // Login is public: no client token is sent (the gateway authenticates itself
        // to Keycloak with the client credentials inside KeycloakAdminClient).
        assertNull(LAST_AUTHORIZATION.get());
    }

    @Test
    void anonymousRequests_areRejectedBeforeRouting() {
        client.get().uri("/api/users/abc")
                .exchange()
                .expectStatus().isUnauthorized();

        assertNull(LAST_PATH.get(), "an anonymous request must not reach the downstream service");
    }

    @Test
    void internalDocsProxy_isNoLongerPublic() {
        client.get().uri("/api-docs")
                .exchange()
                .expectStatus().isUnauthorized();

        assertNull(LAST_PATH.get());
    }

    private void assertForwarded(String uri, String expectedPath) {
        client.get().uri(uri)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TOKEN)
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.path").isEqualTo(expectedPath);

        assertEquals(expectedPath, LAST_PATH.get());
        assertEquals("Bearer " + TOKEN, LAST_AUTHORIZATION.get(),
                "the client token must reach the downstream service unchanged");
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
                LAST_AUTHORIZATION.set(exchange.getRequestHeaders().getFirst(HttpHeaders.AUTHORIZATION));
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
            throw new IllegalStateException("Cannot start the downstream stub", ex);
        }
    }
}
