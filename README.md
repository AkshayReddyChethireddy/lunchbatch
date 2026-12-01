# lunchbatch

Backend for **batched office-lunch delivery**: employees at a company order individually packed meals
from one partner restaurant until a cutoff time; at cutoff the orders are batched into a single kitchen
order, and a dispatch worker turns that batch into a prep list plus one labelled bag per employee.

Two services, one event stream:

| Service | Stack | Responsibility |
|---|---|---|
| [`order-service`](order-service) | Java 21, Spring Boot 3, PostgreSQL, Redis | REST API, capacity-safe order intake, idempotent retries, cutoff batching, transactional outbox |
| [`dispatch-worker`](dispatch-worker) | Go 1.22 (standard library only) | Redis Streams consumer group → kitchen tickets, live per-drop demand stats |

```mermaid
flowchart LR
    C[Employee app] -- "POST /orders<br/>Idempotency-Key" --> O[order-service<br/>Spring Boot]
    O -- "SETNX idempotency" --> R[(Redis)]
    O -- "order + outbox row<br/>(one transaction)" --> P[(PostgreSQL)]
    S[Cutoff scheduler] -- "FOR UPDATE SKIP LOCKED" --> P
    X[Outbox relay] -- "poll unpublished" --> P
    X -- XADD --> ST[[Redis Stream<br/>lunchbatch.events]]
    ST -- "XREADGROUP / XACK<br/>XAUTOCLAIM" --> W[dispatch-worker<br/>Go]
    W -- "tickets, stats" --> R
    K[Restaurant / driver] -- "GET /drops/:id/ticket" --> W
```

## Design decisions

**No overselling under concurrency.** Each lunch drop has a fixed meal capacity. Placing an order takes a
pessimistic row lock on the drop (`SELECT ... FOR UPDATE`), checks remaining capacity, and reserves it in
the same transaction. A `CHECK (reserved_meals <= capacity)` constraint backs this up.
`ConcurrencyIntegrationTest` fires 40 parallel orders at a 10-meal drop and asserts exactly 10 succeed.

**Idempotent order placement.** Clients send an `Idempotency-Key` header. Redis `SET NX` gives a fast
path: a retry gets the original order back (`200`, `Idempotent-Replayed: true`), and a retry that
arrives while the first request is still running gets `409 REQUEST_IN_PROGRESS` instead of a duplicate.
A unique constraint on `(employee_email, idempotency_key)` is the source of truth if Redis loses the key.

**Transactional outbox, no dual writes.** State changes and their events (`OrderPlaced`,
`OrderCancelled`, `BatchCreated`) are committed in one Postgres transaction. A relay publishes unpublished
rows to a Redis Stream. Delivery is at-least-once; consumers de-duplicate on `eventId`.

**Safe to run multiple replicas.** The cutoff job and the outbox relay both claim rows with
`FOR UPDATE SKIP LOCKED`, so every replica can run them without double-batching or double-publishing.

**Resilient consumer.** The Go worker uses a Redis consumer group: it drains its own pending entries on
startup, takes over entries stuck on crashed consumers with `XAUTOCLAIM`, applies counter updates
atomically and exactly once per event (Lua script: `SET NX` dedupe key + `HINCRBY`), and moves malformed
events to a `.dlq` stream so one bad message cannot block the group. It ships with a small RESP2 client
written from scratch, so it has zero third-party dependencies.

## API

| Method | Path | Notes |
|---|---|---|
| `POST` | `/api/restaurants` | Create a restaurant with its menu |
| `GET` | `/api/restaurants/{id}` | |
| `POST` | `/api/drops` | Schedule a delivery: company, office, restaurant, cutoff, capacity |
| `GET` | `/api/drops/{id}` | Includes `reservedMeals` / `remainingMeals` |
| `POST` | `/api/drops/{id}/orders` | Requires `Idempotency-Key`; `409 SOLD_OUT` / `409 CUTOFF_PASSED` |
| `GET` | `/api/orders/{id}` | |
| `POST` | `/api/orders/{id}/cancel` | Allowed until cutoff; releases capacity |
| `POST` | `/api/drops/{id}/close` | Ops override: batch now instead of waiting for cutoff |
| `GET` | `/api/drops/{id}/batch` | |

Errors are RFC 7807 problem documents with a machine-readable `code`. OpenAPI UI: `/swagger-ui.html`.
Health and metrics: `/actuator/health`, `/actuator/metrics`.

Dispatch worker (`:8090`): `GET /drops/{id}/ticket`, `GET /tickets/{batchId}`, `GET /drops/{id}/stats`,
`GET /healthz`, `GET /metrics` (Prometheus text format).

## Run it

```bash
docker compose up --build
./scripts/demo.sh          # creates a drop, places orders (incl. a retry), closes it, prints the kitchen ticket
```

## Tests

```bash
# order-service: needs Postgres + Redis (docker compose up postgres redis)
cd order-service && mvn verify

# dispatch-worker: unit tests always run; Redis integration tests run when REDIS_ADDR is set
cd dispatch-worker && REDIS_ADDR=localhost:6379 go test -race ./...
```

CI (GitHub Actions) runs both suites against real Postgres and Redis service containers and builds both
Docker images.

## Deploy

`k8s/` has manifests for both services: readiness/liveness probes, resource limits, an HPA on the order
service for the pre-cutoff spike, and the pod name as the Redis consumer name. Postgres and Redis are
assumed to be managed services.

## Layout

```
order-service/      Spring Boot app (api, service, domain, outbox) + Flyway migrations + tests
dispatch-worker/    Go worker: cmd/dispatch-worker, internal/resp (Redis client), internal/dispatch
k8s/                Kubernetes manifests
scripts/demo.sh     End-to-end demo
```
