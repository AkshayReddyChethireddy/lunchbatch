package dispatch

import (
	"context"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"os"
	"strings"
	"testing"
	"time"

	"github.com/AkshayReddyChethireddy/lunchbatch/dispatch-worker/internal/resp"
)

// These tests need a real Redis. Set REDIS_ADDR (CI does); they are skipped otherwise.
func testRedis(t *testing.T) *resp.Client {
	t.Helper()
	addr := os.Getenv("REDIS_ADDR")
	if addr == "" {
		t.Skip("REDIS_ADDR not set; skipping Redis integration test")
	}
	c := resp.New(addr)
	t.Cleanup(func() { c.Close() })
	if _, err := c.Do(context.Background(), "FLUSHDB"); err != nil {
		t.Fatalf("redis not reachable at %s: %v", addr, err)
	}
	return c
}

func xadd(t *testing.T, c *resp.Client, stream string, kv ...string) {
	t.Helper()
	if _, err := c.Do(context.Background(), append([]string{"XADD", stream, "*"}, kv...)...); err != nil {
		t.Fatal(err)
	}
}

func TestConsumerEndToEnd(t *testing.T) {
	rdb := testRedis(t)
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()

	stream := "test.events"
	store := NewStore(rdb)
	consumerConn := resp.New(os.Getenv("REDIS_ADDR"))
	defer consumerConn.Close()
	c := NewConsumer(consumerConn, NewStore(consumerConn), Config{
		Stream: stream, Group: "dispatch", Consumer: "t1",
		BatchSize: 10, Block: 200 * time.Millisecond, ClaimMinIdle: time.Minute,
	}, slog.New(slog.NewTextHandler(io.Discard, nil)))

	// Published before the worker starts: must still be consumed (group starts at 0).
	xadd(t, rdb, stream, "eventId", "e1", "eventType", "OrderPlaced",
		"payload", `{"orderId":1,"dropId":3,"mealCount":2,"totalCents":2800}`)
	xadd(t, rdb, stream, "eventId", "e1", "eventType", "OrderPlaced", // redelivered duplicate
		"payload", `{"orderId":1,"dropId":3,"mealCount":2,"totalCents":2800}`)
	xadd(t, rdb, stream, "eventId", "e2", "eventType", "OrderPlaced",
		"payload", `{"orderId":2,"dropId":3,"mealCount":1,"totalCents":1400}`)
	xadd(t, rdb, stream, "eventId", "e3", "eventType", "OrderCancelled",
		"payload", `{"orderId":2,"dropId":3,"mealCount":1,"totalCents":1400}`)
	xadd(t, rdb, stream, "eventId", "e4", "eventType", "BatchCreated", "payload", samplePayload)
	xadd(t, rdb, stream, "eventId", "e5", "eventType", "BatchCreated", "payload", `{"broken":`)

	runCtx, stop := context.WithCancel(ctx)
	done := make(chan struct{})
	go func() { _ = c.Run(runCtx); close(done) }()

	deadline := time.Now().Add(5 * time.Second)
	for c.Metrics.Processed.Load()+c.Metrics.Duplicates.Load()+c.Metrics.DeadLettered.Load() < 6 {
		if time.Now().After(deadline) {
			t.Fatalf("timed out; metrics processed=%d dup=%d dlq=%d",
				c.Metrics.Processed.Load(), c.Metrics.Duplicates.Load(), c.Metrics.DeadLettered.Load())
		}
		time.Sleep(20 * time.Millisecond)
	}
	stop()
	<-done

	if got := c.Metrics.Duplicates.Load(); got != 1 {
		t.Errorf("duplicates = %d, want 1", got)
	}
	if got := c.Metrics.DeadLettered.Load(); got != 1 {
		t.Errorf("dead-lettered = %d, want 1", got)
	}

	stats, err := store.Stats(ctx, 3)
	if err != nil {
		t.Fatal(err)
	}
	if stats.Orders != 1 || stats.Meals != 2 || stats.Cents != 2800 {
		t.Errorf("stats = %+v, want 1 order / 2 meals / 2800 cents", stats)
	}

	pending, err := rdb.Do(ctx, "XPENDING", stream, "dispatch")
	if err != nil {
		t.Fatal(err)
	}
	if pending.Array[0].Int != 0 {
		t.Errorf("expected every entry acked, %d pending", pending.Array[0].Int)
	}
	dlqLen, _ := rdb.Do(ctx, "XLEN", stream+".dlq")
	if dlqLen.Int != 1 {
		t.Errorf("dlq length = %d, want 1", dlqLen.Int)
	}

	// HTTP surface
	srv := httptest.NewServer(NewHandler(store, rdb, c.Metrics))
	defer srv.Close()
	for path, want := range map[string]string{
		"/tickets/7":      `"bags"`,
		"/drops/3/ticket": `"batchId":7`,
		"/drops/3/stats":  `"meals":2`,
		"/metrics":        "dispatch_events_duplicate_total 1",
		"/healthz":        `"ok"`,
	} {
		res, err := http.Get(srv.URL + path)
		if err != nil {
			t.Fatal(err)
		}
		body, _ := io.ReadAll(res.Body)
		res.Body.Close()
		if res.StatusCode != 200 || !strings.Contains(string(body), want) {
			t.Errorf("GET %s -> %d %s, want body containing %s", path, res.StatusCode, body, want)
		}
	}
	res, _ := http.Get(srv.URL + "/tickets/999")
	if res.StatusCode != http.StatusNotFound {
		t.Errorf("missing ticket should 404, got %d", res.StatusCode)
	}
}

func TestStaleEntriesAreClaimedFromDeadConsumer(t *testing.T) {
	rdb := testRedis(t)
	ctx := context.Background()
	stream := "claim.events"

	if _, err := rdb.Do(ctx, "XGROUP", "CREATE", stream, "dispatch", "0", "MKSTREAM"); err != nil {
		t.Fatal(err)
	}
	xadd(t, rdb, stream, "eventId", "c1", "eventType", "OrderPlaced",
		"payload", `{"orderId":9,"dropId":5,"mealCount":1,"totalCents":1000}`)
	// A consumer that reads the entry and then "crashes" without acking.
	if _, err := rdb.Do(ctx, "XREADGROUP", "GROUP", "dispatch", "dead", "COUNT", "10", "STREAMS", stream, ">"); err != nil {
		t.Fatal(err)
	}
	time.Sleep(30 * time.Millisecond)

	c := NewConsumer(rdb, NewStore(rdb), Config{
		Stream: stream, Group: "dispatch", Consumer: "alive",
		BatchSize: 10, Block: 50 * time.Millisecond, ClaimMinIdle: 10 * time.Millisecond,
	}, slog.New(slog.NewTextHandler(io.Discard, nil)))
	c.claimStale(ctx)

	if c.Metrics.Claimed.Load() != 1 || c.Metrics.Processed.Load() != 1 {
		t.Fatalf("claimed=%d processed=%d, want 1/1", c.Metrics.Claimed.Load(), c.Metrics.Processed.Load())
	}
	stats, err := NewStore(rdb).Stats(ctx, 5)
	if err != nil || stats.Meals != 1 {
		t.Fatalf("stats after claim = %+v err=%v", stats, err)
	}
}
