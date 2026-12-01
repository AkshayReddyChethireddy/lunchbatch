package dispatch

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"strings"
	"sync/atomic"
	"time"

	"github.com/AkshayReddyChethireddy/lunchbatch/dispatch-worker/internal/resp"
)

// Config controls how the consumer reads from the Redis Stream.
type Config struct {
	Stream       string
	Group        string
	Consumer     string
	BatchSize    int
	Block        time.Duration
	ClaimMinIdle time.Duration // pending messages idle this long are taken over from dead consumers
}

// Metrics are exported on /metrics.
type Metrics struct {
	Processed    atomic.Int64
	Duplicates   atomic.Int64
	Failed       atomic.Int64
	DeadLettered atomic.Int64
	Claimed      atomic.Int64
}

// Message is one stream entry.
type Message struct {
	ID     string
	Fields map[string]string
}

// Consumer reads order-service events from a consumer group and applies them.
type Consumer struct {
	rdb     *resp.Client
	store   *Store
	cfg     Config
	log     *slog.Logger
	Metrics *Metrics
}

func NewConsumer(rdb *resp.Client, store *Store, cfg Config, log *slog.Logger) *Consumer {
	return &Consumer{rdb: rdb, store: store, cfg: cfg, log: log, Metrics: &Metrics{}}
}

// EnsureGroup creates the consumer group (and stream) if needed, reading from the start
// so events published before the first worker came up are not lost.
func (c *Consumer) EnsureGroup(ctx context.Context) error {
	_, err := c.rdb.Do(ctx, "XGROUP", "CREATE", c.cfg.Stream, c.cfg.Group, "0", "MKSTREAM")
	var rerr resp.Error
	if errors.As(err, &rerr) && strings.HasPrefix(string(rerr), "BUSYGROUP") {
		return nil
	}
	return err
}

// Run processes messages until ctx is cancelled. It first drains this consumer's own
// pending entries (left over from a crash), then reads new ones, and periodically claims
// entries stuck on consumers that died.
func (c *Consumer) Run(ctx context.Context) error {
	if err := c.EnsureGroup(ctx); err != nil {
		return fmt.Errorf("ensure group: %w", err)
	}
	if err := c.drainPending(ctx); err != nil && ctx.Err() == nil {
		c.log.Warn("draining pending entries failed", "err", err)
	}

	lastClaim := time.Now()
	for ctx.Err() == nil {
		if time.Since(lastClaim) >= c.cfg.ClaimMinIdle {
			c.claimStale(ctx)
			lastClaim = time.Now()
		}
		msgs, err := c.read(ctx, ">")
		if err != nil {
			if ctx.Err() != nil {
				break
			}
			c.log.Warn("read failed, backing off", "err", err)
			sleep(ctx, time.Second)
			continue
		}
		for _, m := range msgs {
			c.handleAndAck(ctx, m)
		}
	}
	return nil
}

func (c *Consumer) drainPending(ctx context.Context) error {
	for {
		msgs, err := c.read(ctx, "0")
		if err != nil {
			return err
		}
		if len(msgs) == 0 {
			return nil
		}
		for _, m := range msgs {
			c.handleAndAck(ctx, m)
		}
	}
}

func (c *Consumer) read(ctx context.Context, from string) ([]Message, error) {
	args := []string{"XREADGROUP", "GROUP", c.cfg.Group, c.cfg.Consumer, "COUNT", fmt.Sprint(c.cfg.BatchSize)}
	if from == ">" {
		args = append(args, "BLOCK", fmt.Sprint(c.cfg.Block.Milliseconds()))
	}
	args = append(args, "STREAMS", c.cfg.Stream, from)
	v, err := c.rdb.DoBlocking(ctx, c.cfg.Block, args...)
	if err != nil {
		return nil, err
	}
	if v.Nil || len(v.Array) == 0 {
		return nil, nil
	}
	return parseEntries(v.Array[0].Array[1]), nil
}

func (c *Consumer) claimStale(ctx context.Context) {
	v, err := c.rdb.Do(ctx, "XAUTOCLAIM", c.cfg.Stream, c.cfg.Group, c.cfg.Consumer,
		fmt.Sprint(c.cfg.ClaimMinIdle.Milliseconds()), "0-0", "COUNT", fmt.Sprint(c.cfg.BatchSize))
	if err != nil {
		c.log.Warn("xautoclaim failed", "err", err)
		return
	}
	if len(v.Array) < 2 {
		return
	}
	msgs := parseEntries(v.Array[1])
	c.Metrics.Claimed.Add(int64(len(msgs)))
	for _, m := range msgs {
		c.handleAndAck(ctx, m)
	}
}

func parseEntries(v resp.Value) []Message {
	msgs := make([]Message, 0, len(v.Array))
	for _, e := range v.Array {
		if len(e.Array) < 2 || e.Array[1].Nil { // entry deleted from the stream
			continue
		}
		fields := map[string]string{}
		kv := e.Array[1].Array
		for i := 0; i+1 < len(kv); i += 2 {
			fields[kv[i].Str] = kv[i+1].Str
		}
		msgs = append(msgs, Message{ID: e.Array[0].Str, Fields: fields})
	}
	return msgs
}

// handleAndAck applies one message. Transient errors leave it pending for retry; malformed
// messages are copied to a dead-letter stream and acked so they cannot block the group.
func (c *Consumer) handleAndAck(ctx context.Context, m Message) {
	err := c.Handle(ctx, m)
	var poison *poisonError
	switch {
	case err == nil:
	case errors.As(err, &poison):
		c.Metrics.DeadLettered.Add(1)
		c.log.Error("dead-lettering malformed event", "id", m.ID, "err", err)
		args := []string{"XADD", c.cfg.Stream + ".dlq", "*", "sourceId", m.ID, "error", err.Error()}
		for k, v := range m.Fields {
			args = append(args, k, v)
		}
		if _, dlqErr := c.rdb.Do(ctx, args...); dlqErr != nil {
			c.log.Error("dead-letter write failed, leaving pending", "id", m.ID, "err", dlqErr)
			return
		}
	default:
		c.Metrics.Failed.Add(1)
		c.log.Warn("event failed, will retry", "id", m.ID, "err", err)
		return
	}
	if _, err := c.rdb.Do(ctx, "XACK", c.cfg.Stream, c.cfg.Group, m.ID); err != nil {
		c.log.Warn("ack failed", "id", m.ID, "err", err)
	}
}

type poisonError struct{ err error }

func (p *poisonError) Error() string { return p.err.Error() }
func (p *poisonError) Unwrap() error { return p.err }

type orderEvent struct {
	OrderID    int64 `json:"orderId"`
	DropID     int64 `json:"dropId"`
	MealCount  int   `json:"mealCount"`
	TotalCents int   `json:"totalCents"`
}

// Handle applies a single event. Exposed for tests.
func (c *Consumer) Handle(ctx context.Context, m Message) error {
	eventID, eventType, payload := m.Fields["eventId"], m.Fields["eventType"], m.Fields["payload"]
	if eventID == "" {
		return &poisonError{errors.New("missing eventId")}
	}

	switch eventType {
	case "BatchCreated":
		b, err := ParseBatchCreated([]byte(payload))
		if err != nil {
			return &poisonError{err}
		}
		if err := c.store.SaveTicket(ctx, BuildTicket(b)); err != nil {
			return err
		}
		c.Metrics.Processed.Add(1)
		c.log.Info("kitchen ticket ready", "batchId", b.BatchID, "dropId", b.DropID, "meals", b.MealCount)
		return nil

	case "OrderPlaced", "OrderCancelled":
		var e orderEvent
		if err := json.Unmarshal([]byte(payload), &e); err != nil || e.DropID == 0 {
			return &poisonError{fmt.Errorf("decode %s: %v", eventType, err)}
		}
		sign := 1
		if eventType == "OrderCancelled" {
			sign = -1
		}
		applied, err := c.store.ApplyStats(ctx, eventID, e.DropID, sign, sign*e.MealCount, sign*e.TotalCents)
		if err != nil {
			return err
		}
		if applied {
			c.Metrics.Processed.Add(1)
		} else {
			c.Metrics.Duplicates.Add(1)
		}
		return nil

	default:
		// Unknown event types are skipped so new producers can ship before consumers upgrade.
		c.log.Debug("ignoring event type", "type", eventType)
		return nil
	}
}

func sleep(ctx context.Context, d time.Duration) {
	t := time.NewTimer(d)
	defer t.Stop()
	select {
	case <-ctx.Done():
	case <-t.C:
	}
}
