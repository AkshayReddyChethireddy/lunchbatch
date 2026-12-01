CREATE TABLE restaurant (
    id          BIGSERIAL PRIMARY KEY,
    name        TEXT        NOT NULL,
    cuisine     TEXT        NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE menu_item (
    id             BIGSERIAL PRIMARY KEY,
    restaurant_id  BIGINT  NOT NULL REFERENCES restaurant(id),
    name           TEXT    NOT NULL,
    price_cents    INTEGER NOT NULL CHECK (price_cents > 0),
    active         BOOLEAN NOT NULL DEFAULT TRUE
);
CREATE INDEX idx_menu_item_restaurant ON menu_item(restaurant_id);

-- A lunch drop is one restaurant delivering to one office on one day.
-- Orders are accepted until cutoff_at, then batched into a single kitchen order.
CREATE TABLE lunch_drop (
    id              BIGSERIAL PRIMARY KEY,
    company         TEXT        NOT NULL,
    office_address  TEXT        NOT NULL,
    restaurant_id   BIGINT      NOT NULL REFERENCES restaurant(id),
    delivery_date   DATE        NOT NULL,
    cutoff_at       TIMESTAMPTZ NOT NULL,
    capacity        INTEGER     NOT NULL CHECK (capacity > 0),
    reserved_meals  INTEGER     NOT NULL DEFAULT 0 CHECK (reserved_meals >= 0),
    status          TEXT        NOT NULL DEFAULT 'OPEN',
    version         BIGINT      NOT NULL DEFAULT 0,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT chk_capacity CHECK (reserved_meals <= capacity)
);
CREATE INDEX idx_drop_open_cutoff ON lunch_drop(cutoff_at) WHERE status = 'OPEN';

CREATE TABLE lunch_order (
    id               BIGSERIAL PRIMARY KEY,
    drop_id          BIGINT      NOT NULL REFERENCES lunch_drop(id),
    employee_email   TEXT        NOT NULL,
    idempotency_key  TEXT        NOT NULL,
    status           TEXT        NOT NULL DEFAULT 'PLACED',
    meal_count       INTEGER     NOT NULL,
    total_cents      INTEGER     NOT NULL,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_order_idempotency UNIQUE (employee_email, idempotency_key)
);
CREATE INDEX idx_order_drop ON lunch_order(drop_id);

CREATE TABLE order_line (
    id                BIGSERIAL PRIMARY KEY,
    order_id          BIGINT  NOT NULL REFERENCES lunch_order(id) ON DELETE CASCADE,
    menu_item_id      BIGINT  NOT NULL REFERENCES menu_item(id),
    item_name         TEXT    NOT NULL,
    quantity          INTEGER NOT NULL CHECK (quantity > 0),
    unit_price_cents  INTEGER NOT NULL
);
CREATE INDEX idx_order_line_order ON order_line(order_id);

CREATE TABLE batch (
    id           BIGSERIAL PRIMARY KEY,
    drop_id      BIGINT      NOT NULL UNIQUE REFERENCES lunch_drop(id),
    order_count  INTEGER     NOT NULL,
    meal_count   INTEGER     NOT NULL,
    total_cents  INTEGER     NOT NULL,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Transactional outbox: events are written in the same transaction as state changes
-- and relayed to Redis Streams asynchronously (at-least-once delivery).
CREATE TABLE outbox_event (
    id              BIGSERIAL PRIMARY KEY,
    event_id        UUID        NOT NULL UNIQUE,
    aggregate_type  TEXT        NOT NULL,
    aggregate_id    TEXT        NOT NULL,
    event_type      TEXT        NOT NULL,
    payload         JSONB       NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    published_at    TIMESTAMPTZ
);
CREATE INDEX idx_outbox_unpublished ON outbox_event(id) WHERE published_at IS NULL;
