package com.innowise.apigateway.integration.userservice;

import com.innowise.apigateway.config.UserServiceProperties;
import com.innowise.apigateway.exception.EmailAlreadyExistsException;
import com.innowise.apigateway.exception.UserServiceIntegrationException;
import com.innowise.apigateway.integration.userservice.dto.UserProfileRequest;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Client-level tests with MockWebServer: the internal endpoint contract (path,
 * internal API key header, profile passthrough) and the translation of downstream
 * failures into the exceptions the registration saga reacts to.
 */
class UserServiceClientTest {

    private MockWebServer server;
    private UserServiceClient client;
    private final AtomicReference<RecordedRequest> lastRequest = new AtomicReference<>();

    @BeforeEach
    void setUp() throws IOException {
        server = new MockWebServer();
        server.start();
        client = new UserServiceClient(new UserServiceProperties(baseUrl(), "test-internal-key"));
    }

    @AfterEach
    void tearDown() throws IOException {
        server.shutdown();
    }

    @Test
    void createProfile_postsToTheInternalEndpointWithTheApiKeyAndReturnsTheProfile() throws Exception {
        server.enqueue(new MockResponse()
                .setResponseCode(201)
                .setHeader("Content-Type", "application/json")
                .setBody("{\"id\":\"11111111-1111-1111-1111-111111111111\",\"email\":\"john@example.com\"}"));

        JsonNode profile = client.createProfile(request()).block();

        assertEquals("john@example.com", profile.get("email").asString());

        RecordedRequest recorded = server.takeRequest();
        lastRequest.set(recorded);
        assertEquals("POST", recorded.getMethod());
        assertEquals("/api/internal/users", recorded.getPath());
        assertEquals("test-internal-key", recorded.getHeader("X-Internal-Api-Key"));
    }

    @Test
    void createProfile_conflict_isTranslatedToEmailAlreadyExists() {
        server.enqueue(new MockResponse().setResponseCode(409));

        assertThrows(EmailAlreadyExistsException.class,
                () -> client.createProfile(request()).block());
    }

    @Test
    void createProfile_serverError_isTranslatedToIntegrationException() {
        server.enqueue(new MockResponse().setResponseCode(500));

        assertThrows(UserServiceIntegrationException.class,
                () -> client.createProfile(request()).block());
    }

    @Test
    void createProfile_unavailableService_isTranslatedToIntegrationException() throws IOException {
        server.shutdown();

        assertThrows(UserServiceIntegrationException.class,
                () -> client.createProfile(request()).block());
    }

    private static UserProfileRequest request() {
        return new UserProfileRequest(UUID.randomUUID(), "John", "Doe", "1990-01-01", "john@example.com");
    }

    private String baseUrl() {
        return server.url("/").toString().replaceAll("/$", "");
    }
}
