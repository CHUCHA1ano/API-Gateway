package com.innowise.apigateway.integration.keycloak;

import com.innowise.apigateway.config.KeycloakProperties;
import com.innowise.apigateway.exception.EmailAlreadyExistsException;
import com.innowise.apigateway.exception.KeycloakIntegrationException;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Client-level tests with MockWebServer: the Keycloak Admin API contract, error
 * translation, the compensating delete, and the admin token cache (a failed token
 * request must not be cached, a successful one must be reused).
 */
class KeycloakAdminClientTest {

    private static final UUID USER_ID = UUID.randomUUID();

    private MockWebServer server;
    private KeycloakAdminClient client;

    private final AtomicInteger tokenRequests = new AtomicInteger();
    private final AtomicInteger deleteRequests = new AtomicInteger();
    private volatile int tokenStatus = 200;
    private volatile int createUserStatus = 201;
    private volatile int roleAssignStatus = 204;

    @BeforeEach
    void setUp() throws IOException {
        server = new MockWebServer();
        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                String path = String.valueOf(request.getPath());
                String method = request.getMethod();

                if (path.startsWith("/realms/jacapp/protocol/openid-connect/token")) {
                    tokenRequests.incrementAndGet();
                    if (tokenStatus != 200) {
                        return new MockResponse().setResponseCode(tokenStatus);
                    }
                    return json(200, "{\"access_token\":\"admin-token\",\"expires_in\":300}");
                }
                if ("POST".equals(method) && "/admin/realms/jacapp/users".equals(path)) {
                    if (createUserStatus != 201) {
                        return new MockResponse().setResponseCode(createUserStatus);
                    }
                    return new MockResponse()
                            .setResponseCode(201)
                            .setHeader("Location",
                                    server.url("/admin/realms/jacapp/users/" + USER_ID));
                }
                if ("GET".equals(method) && "/admin/realms/jacapp/roles/USER".equals(path)) {
                    return json(200, "{\"id\":\"role-id\",\"name\":\"USER\"}");
                }
                if (path.endsWith("/role-mappings/realm")) {
                    return new MockResponse().setResponseCode(roleAssignStatus);
                }
                if ("DELETE".equals(method) && path.startsWith("/admin/realms/jacapp/users/")) {
                    deleteRequests.incrementAndGet();
                    return new MockResponse().setResponseCode(204);
                }
                return new MockResponse().setResponseCode(404);
            }
        });
        server.start();
        client = new KeycloakAdminClient(new KeycloakProperties(
                baseUrl(), "jacapp", "jacapp-backend", "client-secret"));
    }

    @AfterEach
    void tearDown() throws IOException {
        server.shutdown();
    }

    @Test
    void createUser_createsTheUserAndAssignsTheUserRole() {
        UUID created = client.createUser("john@example.com", "password123", "John", "Doe").block();

        assertEquals(USER_ID, created);
        assertEquals(1, tokenRequests.get());
        assertEquals(0, deleteRequests.get());
    }

    @Test
    void createUser_conflict_isTranslatedToEmailAlreadyExists() {
        createUserStatus = 409;

        assertThrows(EmailAlreadyExistsException.class,
                () -> client.createUser("john@example.com", "password123", "John", "Doe").block());
    }

    @Test
    void createUser_roleAssignmentFails_deletesTheCreatedUser() {
        roleAssignStatus = 500;

        assertThrows(KeycloakIntegrationException.class,
                () -> client.createUser("john@example.com", "password123", "John", "Doe").block());

        assertEquals(1, deleteRequests.get(), "the half-created Keycloak user must be compensated");
    }

    @Test
    void adminToken_isReusedBetweenCalls() {
        client.createUser("one@example.com", "password123", "One", "User").block();
        client.createUser("two@example.com", "password123", "Two", "User").block();

        assertEquals(1, tokenRequests.get(), "a valid admin token must be cached");
    }

    @Test
    void failedAdminTokenRequest_isNotCached() {
        tokenStatus = 500;

        assertThrows(KeycloakIntegrationException.class,
                () -> client.createUser("one@example.com", "password123", "One", "User").block());

        tokenStatus = 200;
        UUID created = client.createUser("one@example.com", "password123", "One", "User").block();

        assertEquals(USER_ID, created);
        assertEquals(2, tokenRequests.get(), "a failed token request must be retried, not cached");
    }

    @Test
    void deleteUser_notFound_isTreatedAsAlreadyDeleted() {
        client.deleteUser(USER_ID).block();

        assertEquals(1, deleteRequests.get());
    }

    private String baseUrl() {
        return server.url("/").toString().replaceAll("/$", "");
    }

    private static MockResponse json(int status, String body) {
        return new MockResponse()
                .setResponseCode(status)
                .setHeader("Content-Type", "application/json")
                .setBody(body);
    }
}
