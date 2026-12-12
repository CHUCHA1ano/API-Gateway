# apiGateway

API Gateway for jACApp — single entry point for the whole system.

Stack: **Spring Cloud Gateway (WebFlux)** + Spring Boot 4.1.1 / Java 21.

## Responsibilities

- Routes all client traffic to the downstream services (`authService`/Keycloak,
  `userService`, `orderService`, `paymentService`).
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

## Routes

| Path | Downstream | Notes |
|---|---|---|
| `POST /api/auth/login` | Keycloak | rewritten to the token endpoint, public |
| `POST /api/auth/register` | gateway itself | registration saga, public |
| `/api/users/**`, `/api/cards/**` | User Service (`USER_SERVICE_URL`) | profiles and cards; JWT required |
| `/api/orders/**`, `/api/items/**` | Order Service (`ORDER_SERVICE_URL`) | orders and their items; JWT required |
| `/api/payments/**` | Payment Service (`PAYMENT_SERVICE_URL`) | payments; JWT required |

Service URLs are defined per profile (see below). Only the gateway publishes a port
(8080); the other services are reachable only inside the compose network. Internal
Swagger/OpenAPI endpoints are **not** proxied — the docs are not part of the public API.

## Profiles

| Profile | Used for | Service URLs |
|---|---|---|
| `local` (default) | running on the host | `http://localhost:8180`-style defaults; an environment variable of the same name wins |
| `docker` | compose | compose service names (`keycloak:8080`, `user-app:8081`, ...) |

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

The whole stack is assembled by the **master compose in the separate infrastructure
repository** (`../infra`), which builds this service from its `Dockerfile` together
with `authService`, `userService`, `orderService` and `paymentService`. Only the
gateway publishes a port (8080).

This repository keeps no compose file on purpose: infrastructure is versioned
separately from the service code.

## Tests

- `RegistrationFlowTest` — registration saga: happy path, both compensation cases,
  Keycloak-side 409, request validation, JWT requirement.
- `RouteContractTest` — every route forwards to the right downstream with the original
  path and the client's `Authorization` header; login is rewritten; docs are not public.
- `KeycloakAdminClientTest` / `UserServiceClientTest` (MockWebServer) — Admin API contract,
  error translation, compensating delete, admin token cache.
