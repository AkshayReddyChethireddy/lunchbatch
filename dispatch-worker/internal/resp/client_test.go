package resp

import (
	"bufio"
	"bytes"
	"strings"
	"testing"
)

func TestWriteCommandEncodesBulkStrings(t *testing.T) {
	var buf bytes.Buffer
	w := bufio.NewWriter(&buf)
	if err := writeCommand(w, []string{"SET", "k", "héllo"}); err != nil {
		t.Fatal(err)
	}
	want := "*3\r\n$3\r\nSET\r\n$1\r\nk\r\n$6\r\nhéllo\r\n"
	if got := buf.String(); got != want {
		t.Fatalf("got %q want %q", got, want)
	}
}

func TestReadValueParsesNestedStreamReply(t *testing.T) {
	// Shape of an XREADGROUP reply: [[stream, [[id, [field, value]]]]]
	raw := "*1\r\n*2\r\n$6\r\nevents\r\n*1\r\n*2\r\n$3\r\n1-0\r\n*2\r\n$4\r\ntype\r\n$1\r\nX\r\n"
	v, err := readValue(bufio.NewReader(strings.NewReader(raw)))
	if err != nil {
		t.Fatal(err)
	}
	entry := v.Array[0].Array[1].Array[0]
	if entry.Array[0].Str != "1-0" || entry.Array[1].Array[1].Str != "X" {
		t.Fatalf("unexpected parse: %+v", v)
	}
}

func TestReadValueScalarsAndNil(t *testing.T) {
	cases := map[string]Value{
		"+OK\r\n":       {Kind: '+', Str: "OK"},
		":42\r\n":       {Kind: ':', Int: 42},
		"$-1\r\n":       {Kind: '$', Nil: true},
		"*-1\r\n":       {Kind: '*', Nil: true},
		"-ERR boom\r\n": {Kind: '-', Str: "ERR boom"},
	}
	for raw, want := range cases {
		got, err := readValue(bufio.NewReader(strings.NewReader(raw)))
		if err != nil {
			t.Fatalf("%q: %v", raw, err)
		}
		if got.Kind != want.Kind || got.Str != want.Str || got.Int != want.Int || got.Nil != want.Nil {
			t.Fatalf("%q: got %+v want %+v", raw, got, want)
		}
	}
}

func TestReadValueRejectsGarbage(t *testing.T) {
	if _, err := readValue(bufio.NewReader(strings.NewReader("?nope\r\n"))); err == nil {
		t.Fatal("expected error for unknown reply type")
	}
}
