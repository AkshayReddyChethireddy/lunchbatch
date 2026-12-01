package dispatch

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"strconv"
	"time"

	"github.com/AkshayReddyChethireddy/lunchbatch/dispatch-worker/internal/resp"
)

// NewHandler exposes tickets, live stats, health and Prometheus-style metrics.
func NewHandler(store *Store, rdb *resp.Client, m *Metrics) http.Handler {
	mux := http.NewServeMux()

	mux.HandleFunc("GET /healthz", func(w http.ResponseWriter, r *http.Request) {
		ctx, cancel := context.WithTimeout(r.Context(), time.Second)
		defer cancel()
		if _, err := rdb.Do(ctx, "PING"); err != nil {
			http.Error(w, "redis unavailable", http.StatusServiceUnavailable)
			return
		}
		writeJSON(w, http.StatusOK, map[string]string{"status": "ok"})
	})

	mux.HandleFunc("GET /tickets/{batchId}", func(w http.ResponseWriter, r *http.Request) {
		id, ok := pathID(w, r, "batchId")
		if !ok {
			return
		}
		t, err := store.Ticket(r.Context(), id)
		respond(w, t, err)
	})

	mux.HandleFunc("GET /drops/{dropId}/ticket", func(w http.ResponseWriter, r *http.Request) {
		id, ok := pathID(w, r, "dropId")
		if !ok {
			return
		}
		t, err := store.TicketForDrop(r.Context(), id)
		respond(w, t, err)
	})

	mux.HandleFunc("GET /drops/{dropId}/stats", func(w http.ResponseWriter, r *http.Request) {
		id, ok := pathID(w, r, "dropId")
		if !ok {
			return
		}
		s, err := store.Stats(r.Context(), id)
		respond(w, s, err)
	})

	mux.HandleFunc("GET /metrics", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "text/plain; version=0.0.4")
		for _, c := range []struct {
			name string
			v    int64
		}{
			{"dispatch_events_processed_total", m.Processed.Load()},
			{"dispatch_events_duplicate_total", m.Duplicates.Load()},
			{"dispatch_events_failed_total", m.Failed.Load()},
			{"dispatch_events_dead_lettered_total", m.DeadLettered.Load()},
			{"dispatch_events_claimed_total", m.Claimed.Load()},
		} {
			fmt.Fprintf(w, "# TYPE %s counter\n%s %d\n", c.name, c.name, c.v)
		}
	})
	return mux
}

func pathID(w http.ResponseWriter, r *http.Request, name string) (int64, bool) {
	id, err := strconv.ParseInt(r.PathValue(name), 10, 64)
	if err != nil || id <= 0 {
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": name + " must be a positive integer"})
		return 0, false
	}
	return id, true
}

func respond(w http.ResponseWriter, body any, err error) {
	switch {
	case err == nil:
		writeJSON(w, http.StatusOK, body)
	case errors.Is(err, ErrNotFound):
		writeJSON(w, http.StatusNotFound, map[string]string{"error": "not found"})
	default:
		writeJSON(w, http.StatusInternalServerError, map[string]string{"error": "internal error"})
	}
}

func writeJSON(w http.ResponseWriter, status int, body any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(body)
}
