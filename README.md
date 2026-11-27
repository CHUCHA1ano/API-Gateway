# apiGateway

API Gateway for jACApp — single entry point for the whole system.

Stack: **Spring Cloud Gateway (WebFlux)** + Spring Boot 4.1.1 / Java 21.

## Responsibilities

- Routes all client traffic to the downstream services (`authService`/Keycloak, `userService`, `orderService`).
- Checks the JWT access token on every endpoint except **Login** and **Register**.
- Custom registration flow: credentials go to the Authentication Service (Keycloak),
  profile data goes to the User Service (`POST /api/internal/users`); the gateway
  compensates (deletes the Keycloak user) if the profile write fails.

## Registration (canonical client path)

**`POST /api/auth/register`** — the only registration path clients should use.
It is handled by the gateway itself (not routed downstream); the gateway orchestrates
both services:

1. **Authentication Service** (Keycloak Admin API): user + `USER` role are created;
   if the role assignment fails, the created user is deleted.
2. **User Service**: `POST /api/internal/users` (internal API key header) saves the profile
   under the Keycloak-generated id. This endpoint is not routed through the gateway and is
   hidden from Swagger.
3. If step 2 fails (409/500/timeout), the gateway **compensates** by deleting the Keycloak
   user — a ghost account is left behind only if the compensating delete itself fails.

Response: **201** with the saved profile (the User Service response body is passed through).

The gateway also routes `POST /api/users` to the User Service — that is the service's own
endpoint (it talks to Keycloak itself). It is **not** the intended client registration path.

## Build

```bash
./mvnw clean package        # Linux/macOS
mvnw.cmd clean package      # Windows
```

## Run (local)

```bash
mvnw.cmd spring-boot:run    # profile: local
```

## Run (docker)

Built and started by `docker-compose.yaml` in this repository (profile: docker,
service `api-gateway`, port 8080). The compose also builds `../authService`,
`../userService` and `../orderService` — all four repositories must sit next to
each other.

## Routes

| Path | Downstream | Notes |
|---|---|---|
| `POST /api/auth/login` | Keycloak | rewritten to the token endpoint |
| `POST /api/auth/register` | gateway itself | registration saga (Keycloak + profile) |
| `/api/users/**` | `USER_SERVICE_URL` (8081) | user profiles, cards |
| `/api/orders/**` | `ORDER_SERVICE_URL` (8082) | orders; JWT required |
| `/swagger-ui/**`, `/api-docs/**`, `/v3/api-docs/**` | `USER_SERVICE_URL` | userService OpenAPI |

`ORDER_SERVICE_URL` defaults to `http://localhost:8082` locally and is set to
`http://order-app:8082` in the docker compose.

Only the userService Swagger UI is proxied: `/api-docs` is a single path and cannot
point at two services. orderService OpenAPI is available directly on port 8082.

## Status

Implemented: routes (login proxy, `/api/users/**`, `/api/orders/**`, swagger proxy),
reactive JWT security, the custom registration flow with compensation, and tests for
the whole flow (`RegistrationFlowTest`, `OrderRouteTest`, WebTestClient with mocked
downstream clients).
