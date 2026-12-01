package dispatch

import (
	"context"
	"encoding/json"
	"errors"
	"strconv"
	"time"

	"github.com/AkshayReddyChethireddy/lunchbatch/dispatch-worker/internal/resp"
)

// ErrNotFound is returned when a ticket or stats entry does not exist.
var ErrNotFound = errors.New("not found")

const dedupeTTL = 7 * 24 * time.Hour

// applyStatsScript atomically de-duplicates an event and applies its counter deltas,
// so a redelivered OrderPlaced/OrderCancelled never double-counts.
// KEYS[1]=dedupe key, KEYS[2]=stats hash; ARGV = ttlSeconds, ordersDelta, mealsDelta, centsDelta
const applyStatsScript = `
if redis.call('SET', KEYS[1], '1', 'NX', 'EX', ARGV[1]) then
  redis.call('HINCRBY', KEYS[2], 'orders', ARGV[2])
  redis.call('HINCRBY', KEYS[2], 'meals', ARGV[3])
  redis.call('HINCRBY', KEYS[2], 'cents', ARGV[4])
  return 1
end
return 0`

// Store persists tickets and live stats in Redis.
type Store struct {
	rdb *resp.Client
}

func NewStore(rdb *resp.Client) *Store { return &Store{rdb: rdb} }

func ticketKey(batchID int64) string    { return "ticket:batch:" + strconv.FormatInt(batchID, 10) }
func dropTicketKey(dropID int64) string { return "ticket:drop:" + strconv.FormatInt(dropID, 10) }
func statsKey(dropID int64) string      { return "stats:drop:" + strconv.FormatInt(dropID, 10) }
func dedupeKey(eventID string) string   { return "dedupe:event:" + eventID }

// SaveTicket is idempotent: re-processing the same BatchCreated overwrites with identical content.
func (s *Store) SaveTicket(ctx context.Context, t KitchenTicket) error {
	body, err := json.Marshal(t)
	if err != nil {
		return err
	}
	if _, err := s.rdb.Do(ctx, "SET", ticketKey(t.BatchID), string(body)); err != nil {
		return err
	}
	_, err = s.rdb.Do(ctx, "SET", dropTicketKey(t.DropID), strconv.FormatInt(t.BatchID, 10))
	return err
}

func (s *Store) Ticket(ctx context.Context, batchID int64) (KitchenTicket, error) {
	var t KitchenTicket
	v, err := s.rdb.Do(ctx, "GET", ticketKey(batchID))
	if err != nil {
		return t, err
	}
	if v.Nil {
		return t, ErrNotFound
	}
	return t, json.Unmarshal([]byte(v.Str), &t)
}

func (s *Store) TicketForDrop(ctx context.Context, dropID int64) (KitchenTicket, error) {
	v, err := s.rdb.Do(ctx, "GET", dropTicketKey(dropID))
	if err != nil {
		return KitchenTicket{}, err
	}
	if v.Nil {
		return KitchenTicket{}, ErrNotFound
	}
	batchID, err := strconv.ParseInt(v.Str, 10, 64)
	if err != nil {
		return KitchenTicket{}, err
	}
	return s.Ticket(ctx, batchID)
}

// ApplyStats adds deltas to a drop's live counters exactly once per eventID.
// It reports whether the deltas were applied (false means the event was a duplicate).
func (s *Store) ApplyStats(ctx context.Context, eventID string, dropID int64, orders, meals, cents int) (bool, error) {
	v, err := s.rdb.Do(ctx, "EVAL", applyStatsScript, "2", dedupeKey(eventID), statsKey(dropID),
		strconv.Itoa(int(dedupeTTL.Seconds())), strconv.Itoa(orders), strconv.Itoa(meals), strconv.Itoa(cents))
	if err != nil {
		return false, err
	}
	return v.Int == 1, nil
}

// DropStats is the live demand picture for one drop.
type DropStats struct {
	DropID int64 `json:"dropId"`
	Orders int64 `json:"orders"`
	Meals  int64 `json:"meals"`
	Cents  int64 `json:"cents"`
}

func (s *Store) Stats(ctx context.Context, dropID int64) (DropStats, error) {
	st := DropStats{DropID: dropID}
	v, err := s.rdb.Do(ctx, "HGETALL", statsKey(dropID))
	if err != nil {
		return st, err
	}
	if len(v.Array) == 0 {
		return st, ErrNotFound
	}
	for i := 0; i+1 < len(v.Array); i += 2 {
		n, _ := strconv.ParseInt(v.Array[i+1].Str, 10, 64)
		switch v.Array[i].Str {
		case "orders":
			st.Orders = n
		case "meals":
			st.Meals = n
		case "cents":
			st.Cents = n
		}
	}
	return st, nil
}
