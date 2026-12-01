// Command dispatch-worker consumes lunchbatch order events from a Redis Stream and
// produces kitchen tickets and live per-drop demand stats.
package main

import (
	"context"
	"errors"
	"log/slog"
	"net/http"
	"os"
	"os/signal"
	"strconv"
	"syscall"
	"time"

	"github.com/AkshayReddyChethireddy/lunchbatch/dispatch-worker/internal/dispatch"
	"github.com/AkshayReddyChethireddy/lunchbatch/dispatch-worker/internal/resp"
)

func main() {
	log := slog.New(slog.NewJSONHandler(os.Stdout, nil))

	hostname, _ := os.Hostname()
	cfg := dispatch.Config{
		Stream:       env("EVENTS_STREAM", "lunchbatch.events"),
		Group:        env("CONSUMER_GROUP", "dispatch"),
		Consumer:     env("CONSUMER_NAME", hostname),
		BatchSize:    envInt("BATCH_SIZE", 50),
		Block:        time.Duration(envInt("BLOCK_MS", 5000)) * time.Millisecond,
		ClaimMinIdle: time.Duration(envInt("CLAIM_MIN_IDLE_MS", 60000)) * time.Millisecond,
	}

	// Separate connections: the consumer's blocking XREADGROUP must not stall HTTP reads.
	consumerRedis := resp.New(env("REDIS_ADDR", "localhost:6379"))
	apiRedis := resp.New(env("REDIS_ADDR", "localhost:6379"))
	defer consumerRedis.Close()
	defer apiRedis.Close()

	consumer := dispatch.NewConsumer(consumerRedis, dispatch.NewStore(consumerRedis), cfg, log)
	srv := &http.Server{
		Addr:              ":" + env("PORT", "8090"),
		Handler:           dispatch.NewHandler(dispatch.NewStore(apiRedis), apiRedis, consumer.Metrics),
		ReadHeaderTimeout: 5 * time.Second,
	}

	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGINT, syscall.SIGTERM)
	defer stop()

	go func() {
		log.Info("http listening", "addr", srv.Addr)
		if err := srv.ListenAndServe(); err != nil && !errors.Is(err, http.ErrServerClosed) {
			log.Error("http server failed", "err", err)
			stop()
		}
	}()

	log.Info("consuming", "stream", cfg.Stream, "group", cfg.Group, "consumer", cfg.Consumer)
	if err := consumer.Run(ctx); err != nil {
		log.Error("consumer stopped", "err", err)
	}

	shutdownCtx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	_ = srv.Shutdown(shutdownCtx)
	log.Info("shut down cleanly")
}

func env(key, def string) string {
	if v := os.Getenv(key); v != "" {
		return v
	}
	return def
}

func envInt(key string, def int) int {
	if v, err := strconv.Atoi(os.Getenv(key)); err == nil && v > 0 {
		return v
	}
	return def
}
