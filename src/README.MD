[![CI](https://github.com/rushikatti/Slotwise-/actions/workflows/ci.yml/badge.svg)](https://github.com/rushikatti/Slotwise-/actions/workflows/ci.yml)

# SlotWise

A multi-tenant booking and reservation backend. Businesses (clinics, gyms, coworking spaces) manage bookable resources and time slots; customers book them. The interesting parts are correctness under concurrency, cache invalidation, and asynchronous notifications, not CRUD.

**Live demo:** https://slotwise-hoxk.onrender.com (API only, no UI). It runs on free hosting, so the first request after a period of inactivity can take a minute or two while the service wakes up. Try it with the demo accounts below, for example `customer1@test.com` / `Pass12345`.

## Highlights

- **No double bookings**, even under 20 simultaneous requests for the same slot (optimistic locking plus a database-level unique index, verified by a concurrency test).
- **Waitlist:** a cancelled booking is handed to the next person in line inside the same transaction.
- **Multi-tenant isolation:** every query is scoped to the caller's tenant; another tenant's data looks like it does not exist (404).
- **Redis cache-aside** for slot availability with **after-commit invalidation**.
- **Async notifications:** bookings publish an event to RabbitMQ after the transaction commits; a separate worker process consumes it.
- **Per-user rate limiting** on the booking endpoint using an atomic Redis token bucket (Lua script).
- **JWT auth**, bcrypt password hashing, role-based authorization (`SUPER_ADMIN`, `BUSINESS_OWNER`, `CUSTOMER`).
- Dockerized: one `docker compose up` starts the API, the worker, PostgreSQL, Redis and RabbitMQ.

## Architecture

```mermaid
flowchart LR
    Client([Client]) -->|REST /api/v1| API[Spring Boot API]
    API -->|JPA + Flyway| PG[(PostgreSQL)]
    API -->|availability cache<br/>rate limiting| Redis[(Redis)]
    API -->|publish after commit| MQ[[RabbitMQ<br/>booking.confirmations]]
    MQ -->|consume| Worker[Worker<br/>same jar, profile=worker]
```

### Booking flow

```mermaid
sequenceDiagram
    participant C as Customer
    participant A as API
    participant R as Redis
    participant D as PostgreSQL
    participant Q as RabbitMQ
    participant W as Worker

    C->>A: POST /api/v1/bookings {slotId}
    A->>R: take a token (rate limit)
    A->>D: BEGIN, load slot, set BOOKED (version check), insert booking
    D-->>A: COMMIT
    A->>R: delete cached availability for that day
    A->>Q: publish BookingConfirmedEvent
    A-->>C: 201 Created
    Q->>W: deliver event
    W->>W: send confirmation (mock email, logged)
```

## Tech stack and why

| Concern | Choice | Why |
|---|---|---|
| Language / framework | Java 17, Spring Boot 4 | Mature transaction management, security and data stack |
| Database | PostgreSQL + Flyway | Booking correctness depends on transactions and constraints; Flyway keeps the schema versioned |
| Cache and rate limiter | Redis | Fast shared state across API instances; atomic Lua scripts |
| Queue | RabbitMQ | Durable queue with acknowledgements; decouples slow side effects from the request |
| Auth | JWT (jjwt) + bcrypt | Stateless auth, easy to scale horizontally |
| Tests | JUnit 5, real HTTP calls against a random port | Tests run against real Postgres and Redis, so they exercise the actual locking and caching |
| Packaging | Docker, docker-compose | One-command local environment |

## Run it locally

Prerequisites: Docker Desktop.

```bash
# 1. create your secrets file
cp .env.example .env        # then edit DB_PASSWORD and JWT_SECRET

# 2. build and start everything (first build takes a few minutes)
docker compose up --build -d

# 3. load demo data (tenants, owners, customers, resources, slots)
docker compose exec -T postgres psql -U postgres -d slotwise -v ON_ERROR_STOP=1 < seed/seed.sql
```

On Windows PowerShell, step 3 is:

```powershell
Get-Content seed\seed.sql -Raw | docker compose exec -T postgres psql -U postgres -d slotwise -v ON_ERROR_STOP=1
```

The API listens on `http://localhost:8080`. The RabbitMQ management UI is on `http://localhost:15672` (login `guest` / `guest`). Startup can take a couple of minutes on a small machine.

### Demo accounts (password for all: `Pass12345`)

| Email | Role | Tenant |
|---|---|---|
| `admin@test.com` | SUPER_ADMIN | none |
| `owner1@test.com` | BUSINESS_OWNER | Sharma Clinic |
| `customer1@test.com`, `customer2@test.com` | CUSTOMER | Sharma Clinic |
| `owner2@test.com` | BUSINESS_OWNER | FitZone Gym |
| `customer3@test.com` | CUSTOMER | FitZone Gym |

### Try it

Resource ids are not guaranteed by the seed, so look one up by name first:

```bash
RID=$(docker compose exec -T postgres psql -U postgres -d slotwise -At -c "select id from resources where name='Dr. Sharma'")

TOKEN=$(curl -s -X POST localhost:8080/api/v1/auth/login -H 'Content-Type: application/json' \
  -d '{"email":"customer1@test.com","password":"Pass12345"}' | sed 's/.*"accessToken":"\([^"]*\)".*/\1/')

# list slots for a weekday within the next two weeks
curl -s -H "Authorization: Bearer $TOKEN" "localhost:8080/api/v1/resources/$RID/slots?date=2026-11-17"

# book one (use an id from the list above)
curl -s -X POST localhost:8080/api/v1/bookings -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' -d '{"slotId": 123}'

# the worker container logs the confirmation
docker compose logs worker | grep "MOCK EMAIL"
```

### Run the tests

The tests are integration tests against a real PostgreSQL (`localhost:5432`, database `slotwise`) and a real Redis (`localhost:6379`). Override the database credentials with environment variables if yours differ (`SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD`).

```bash
./mvnw test
```

| Test | What it proves |
|---|---|
| `BookingConcurrencyTest` | 20 threads race for one slot: exactly 1 succeeds, 19 are rejected, 1 confirmed booking in the database |
| `ApiFlowIntegrationTest` | register/login/protected routes, full book/cancel cycle with correct availability immediately after each change, tenant isolation, role enforcement (403), rate limiting (429 with `Retry-After`) |

## API overview

Interactive docs (Swagger UI): https://slotwise-hoxk.onrender.com/swagger-ui/index.html, or `http://localhost:8080/swagger-ui/index.html` when running locally. Log in with `POST /auth/login`, click **Authorize**, and paste the `accessToken`.

Base path `/api/v1`. All responses use one envelope: `{ "data": ..., "error": null, "success": true, "timestamp": "..." }`.

| Method | Path | Role | Description |
|---|---|---|---|
| POST | `/auth/register` | public | Create a customer account in a tenant |
| POST | `/auth/login` | public | Returns `accessToken` (JWT, 15 minutes) |
| POST | `/tenants` | SUPER_ADMIN | Create a tenant |
| GET | `/tenants` | SUPER_ADMIN | List all tenants |
| GET | `/tenants/{id}` | SUPER_ADMIN, or any user for their own tenant | Get one tenant |
| POST | `/resources` | BUSINESS_OWNER | Create a resource (doctor, trainer, room) in your tenant |
| GET | `/resources/{id}` | OWNER, CUSTOMER | Get one resource (404 if it belongs to another tenant) |
| GET | `/resources?page&size` | OWNER, CUSTOMER | List your tenant's resources, paginated (default 20) |
| POST | `/resources/{id}/availability-rules` | BUSINESS_OWNER | Define days, time window and slot length |
| GET | `/resources/{id}/availability-rules` | BUSINESS_OWNER | List rules |
| POST | `/resources/{id}/slots/generate?from&to` | BUSINESS_OWNER | Generate slots from the rules (idempotent, max 31 days) |
| GET | `/resources/{id}/slots?date=YYYY-MM-DD` | OWNER, CUSTOMER | Slots for one day (cached) |
| POST | `/bookings` | CUSTOMER | Book a slot (rate limited) |
| GET | `/bookings?page&size` | CUSTOMER | My bookings, paginated (default 20, max 100) |
| POST | `/bookings/{id}/cancel` | CUSTOMER | Cancel; hands the slot to the first person on the waitlist, or frees it |
| POST | `/waitlist` `{slotId}` | CUSTOMER | Join the waitlist for a fully booked slot (rate limited); returns your queue position |
| GET | `/waitlist?page&size` | CUSTOMER | My waitlist entries and positions, paginated |
| DELETE | `/waitlist/{id}` | CUSTOMER | Leave the waitlist |

Status codes: `201` created, `400` validation, `401`/`403` auth, `404` not found (also used to hide other tenants' data), `409` conflict (slot taken, already cancelled), `429` rate limited.

## Design decisions and tradeoffs

### Preventing double bookings

Three independent layers, so no single bug can cause a double booking:

1. **Optimistic locking.** `Slot` has a `@Version` column. `BookingService.create` flips the slot to `BOOKED` and flushes inside a transaction; if two transactions loaded the same version, the second flush fails and that request is rejected.
2. **A partial unique index in PostgreSQL**: `UNIQUE (slot_id) WHERE status = 'CONFIRMED'`. Even if application code were wrong, the database refuses a second active booking for a slot. Cancelled bookings do not count, so a slot can be rebooked.
3. **`UNIQUE (resource_id, start_time)` on slots**, so slot generation can never create duplicates, and running it twice creates nothing new.

Why optimistic over pessimistic (`SELECT ... FOR UPDATE`): contention on any single slot is low and short-lived, so avoiding row locks keeps throughput high, and losers get an immediate rejection instead of queueing behind a lock. Under heavy contention on one hot slot, pessimistic locking would waste fewer attempts; for this workload the tradeoff favors optimistic.

### Caching availability (cache-aside with delete-on-write)

- Reads check Redis first (`slots:{tenantId}:{resourceId}:{date}`, 60 second TTL). On a miss they query PostgreSQL and store the result.
- Writes (booking, cancellation, slot generation) **delete** the affected keys rather than updating them. Deleting is simpler and avoids two writers leaving the cache in the wrong order.
- **Deletes happen after the transaction commits** (`TransactionSynchronization.afterCommit`). Deleting inside the transaction would let a concurrent reader re-cache the old, not-yet-committed data, which then stays stale for a full TTL.
- The key contains the tenant id, and keys are only written after the ownership check passes, so a tenant can never read another tenant's cached data.
- **The cache is never the source of truth.** Booking validates against the database, so a stale cache can show a slot as open but can never cause a double booking.
- Redis failures are logged and treated as a cache miss, so a Redis outage degrades performance, not correctness.

Known limitations: if Redis is down at the moment of eviction, stale data lives until the TTL expires. A reader that loaded the database just before a commit can still write its older result after the eviction; the 60 second TTL bounds this, and the worst outcome is a clean conflict at booking time.

### Asynchronous notifications

`create` does not send the confirmation itself. After the commit it publishes a small JSON event to a durable RabbitMQ queue and returns. A separate worker process (the same jar started with the `worker` Spring profile, a second container in compose) consumes it and logs a mock email. This keeps the request fast, and a notification failure cannot undo a valid booking. Publishing happens after commit so the system never announces a booking that rolled back.

Known limitation: if the process crashes between the database commit and the publish, the event is lost. The production fix is the **transactional outbox pattern** (write the event to a table in the same transaction and relay it). There is also no retry or dead-letter queue yet.

### Rate limiting

A **token bucket per user** stored in Redis: capacity 5, refilling 5 tokens per minute (configurable with `ratelimit.booking.capacity` and `ratelimit.booking.refill-per-minute`). The take-a-token step runs as a Lua script inside Redis, so it is atomic across multiple API instances. Every attempt counts, including failed ones, which also discourages slot-guessing. When the bucket is empty the API answers `429` with a `Retry-After` header. The limiter **fails open**: if Redis is unreachable it allows the request, because a broken limiter should not take booking down.

### Waitlist

When a slot is `BOOKED`, customers can queue for it (`POST /waitlist`). When the holder cancels, the slot goes **straight to the customer who has waited longest**: their booking is created inside the cancellation transaction, the slot never becomes `AVAILABLE`, and a confirmation event is published after commit. Handing the slot over inside one transaction means nobody can "snipe" a freed slot between the cancellation and the promotion.

The subtle part is a race between a cancellation and a customer joining the queue at the same moment: the cancel could check "nobody is waiting", the join could commit, and the cancel could then free the slot, stranding the new waiter. To prevent it, cancel, join and leave all take a **row lock on the slot** (`SELECT ... FOR UPDATE`), so they run one at a time per slot and each sees the other's committed result. A partial unique index (`UNIQUE (slot_id, user_id) WHERE status = 'WAITING'`) stops duplicate entries, and the old booking is flushed as `CANCELLED` before the new one is inserted so the one-active-booking-per-slot index is never violated.

Tradeoffs: promotion is automatic and immediate (simple and fair, but the promoted customer cannot decline; they can cancel the booking, which promotes the next person). An offer-and-confirm flow with an expiry timer would be friendlier but needs scheduled jobs.

### Multi-tenancy

Row-level tenant scoping in the application layer: the tenant id comes from the verified JWT, and repository lookups filter by it (for example `findByIdAndResourceTenantId`). Cross-tenant access returns 404, not 403, so ids cannot be probed. A stronger option for the future is PostgreSQL row-level security as defence in depth.

## Deployment

The live demo runs on free tiers:

| Component | Where |
|---|---|
| API and queue consumer | Render web service built from the `Dockerfile` (one service started with the `worker` profile, so it both serves requests and consumes the queue) |
| Database | Render Postgres (free) |
| Cache and rate limiting | Render Key Value (free, in-memory) |
| Message broker | CloudAMQP (free "Little Lemur" plan) |

Configuration is entirely through environment variables (`SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD`, `SPRING_DATA_REDIS_URL`, `SPRING_RABBITMQ_ADDRESSES`, `SPRING_PROFILES_ACTIVE`, `JWT_SECRET`); no secrets are committed. Flyway creates the schema on first start, and `seed/seed.sql` loads the demo data.

Free-tier caveats: the web service sleeps when idle and takes a while to wake; the free Postgres database expires after 30 days and would need to be re-created and re-seeded; the free Redis loses its data on restart, which only means a cold cache and fresh rate-limit buckets. In a production setup the API and the worker would be separate services (as in `docker-compose.yml`).

## Not built yet

- Offer-and-confirm waitlist promotion with an expiry (promotion is currently automatic)
- Transactional outbox, retries and dead-letter queue for notifications
- Refresh tokens (access tokens last 15 minutes)
- Tenant update and delete endpoints (tenants can be created and read, not edited)

## Project layout

```
src/main/java/com/slotwise
  controller/   REST endpoints
  service/      booking, availability, auth logic, Redis slot cache
  ratelimit/    token-bucket limiter and 429 handling
  messaging/    RabbitMQ publisher, queue config, worker
  entity/ repository/ dto/ exception/ config/
src/main/resources/db/migration   Flyway migrations
seed/seed.sql                     demo data
Dockerfile, docker-compose.yml
```
