// Package resp is a minimal, dependency-free Redis client speaking RESP2.
//
// It implements just enough of the protocol for the dispatch worker: command
// encoding, the five reply types, and a single connection guarded by a mutex
// with transparent reconnect on I/O errors.
package resp

import (
	"bufio"
	"context"
	"errors"
	"fmt"
	"io"
	"net"
	"strconv"
	"sync"
	"time"
)

// ErrNil is returned by helpers when Redis replies with a nil bulk string or nil array.
var ErrNil = errors.New("resp: nil reply")

// Error is a Redis error reply such as "BUSYGROUP Consumer Group name already exists".
type Error string

func (e Error) Error() string { return string(e) }

// Value is one decoded RESP reply. Exactly one of the fields is meaningful, by Kind.
type Value struct {
	Kind  byte // '+', '-', ':', '$', '*'
	Str   string
	Int   int64
	Array []Value
	Nil   bool
}

// Client is safe for concurrent use; commands are serialised over one connection.
type Client struct {
	addr    string
	timeout time.Duration

	mu   sync.Mutex
	conn net.Conn
	rd   *bufio.Reader
	wr   *bufio.Writer
}

// New returns a client for addr ("host:port"). The connection is opened lazily.
func New(addr string) *Client {
	return &Client{addr: addr, timeout: 5 * time.Second}
}

// Close closes the underlying connection, if any.
func (c *Client) Close() error {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.conn == nil {
		return nil
	}
	err := c.conn.Close()
	c.conn = nil
	return err
}

// Do sends one command and reads its reply. Error replies are returned as Error.
func (c *Client) Do(ctx context.Context, args ...string) (Value, error) {
	return c.do(ctx, 0, args...)
}

// DoBlocking is Do for commands that may block server-side for up to blockFor.
func (c *Client) DoBlocking(ctx context.Context, blockFor time.Duration, args ...string) (Value, error) {
	return c.do(ctx, blockFor, args...)
}

func (c *Client) do(ctx context.Context, blockFor time.Duration, args ...string) (Value, error) {
	c.mu.Lock()
	defer c.mu.Unlock()

	if err := ctx.Err(); err != nil {
		return Value{}, err
	}
	if c.conn == nil {
		if err := c.connect(ctx); err != nil {
			return Value{}, err
		}
	}

	deadline := time.Now().Add(c.timeout + blockFor)
	if d, ok := ctx.Deadline(); ok && d.Before(deadline) {
		deadline = d
	}
	_ = c.conn.SetDeadline(deadline)

	if err := writeCommand(c.wr, args); err != nil {
		c.reset()
		return Value{}, err
	}
	v, err := readValue(c.rd)
	if err != nil {
		c.reset()
		return Value{}, err
	}
	if v.Kind == '-' {
		return v, Error(v.Str)
	}
	return v, nil
}

func (c *Client) connect(ctx context.Context) error {
	d := net.Dialer{Timeout: c.timeout}
	conn, err := d.DialContext(ctx, "tcp", c.addr)
	if err != nil {
		return fmt.Errorf("resp: dial %s: %w", c.addr, err)
	}
	c.conn = conn
	c.rd = bufio.NewReader(conn)
	c.wr = bufio.NewWriter(conn)
	return nil
}

// reset drops a connection whose protocol state is unknown after an I/O error.
func (c *Client) reset() {
	if c.conn != nil {
		_ = c.conn.Close()
	}
	c.conn = nil
}

func writeCommand(w *bufio.Writer, args []string) error {
	if _, err := fmt.Fprintf(w, "*%d\r\n", len(args)); err != nil {
		return err
	}
	for _, a := range args {
		if _, err := fmt.Fprintf(w, "$%d\r\n%s\r\n", len(a), a); err != nil {
			return err
		}
	}
	return w.Flush()
}

func readLine(r *bufio.Reader) (string, error) {
	line, err := r.ReadString('\n')
	if err != nil {
		return "", err
	}
	if len(line) < 2 || line[len(line)-2] != '\r' {
		return "", fmt.Errorf("resp: malformed line %q", line)
	}
	return line[:len(line)-2], nil
}

func readValue(r *bufio.Reader) (Value, error) {
	line, err := readLine(r)
	if err != nil {
		return Value{}, err
	}
	if line == "" {
		return Value{}, errors.New("resp: empty reply line")
	}
	kind, body := line[0], line[1:]
	switch kind {
	case '+', '-':
		return Value{Kind: kind, Str: body}, nil
	case ':':
		n, err := strconv.ParseInt(body, 10, 64)
		if err != nil {
			return Value{}, fmt.Errorf("resp: bad integer %q", body)
		}
		return Value{Kind: kind, Int: n}, nil
	case '$':
		n, err := strconv.Atoi(body)
		if err != nil {
			return Value{}, fmt.Errorf("resp: bad bulk length %q", body)
		}
		if n < 0 {
			return Value{Kind: kind, Nil: true}, nil
		}
		buf := make([]byte, n+2)
		if _, err := io.ReadFull(r, buf); err != nil {
			return Value{}, err
		}
		return Value{Kind: kind, Str: string(buf[:n])}, nil
	case '*':
		n, err := strconv.Atoi(body)
		if err != nil {
			return Value{}, fmt.Errorf("resp: bad array length %q", body)
		}
		if n < 0 {
			return Value{Kind: kind, Nil: true}, nil
		}
		arr := make([]Value, n)
		for i := range arr {
			if arr[i], err = readValue(r); err != nil {
				return Value{}, err
			}
		}
		return Value{Kind: kind, Array: arr}, nil
	default:
		return Value{}, fmt.Errorf("resp: unknown reply type %q", kind)
	}
}
