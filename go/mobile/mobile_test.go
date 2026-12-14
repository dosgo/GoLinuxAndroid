package mobile

import (
	"path/filepath"
	"strings"
	"testing"
)

func TestGuestMemoryBytesFor(t *testing.T) {
	cases := []struct {
		in   int64
		want uint64
	}{
		{0, 1024 << 20},
		{2048, 2048 << 20},
		{128, 512 << 20},
		{16384, 3072 << 20},
	}
	for _, c := range cases {
		if got := guestMemoryBytesFor(c.in); got != c.want {
			t.Fatalf("guestMemoryBytesFor(%d) = %d, want %d", c.in, got, c.want)
		}
	}
}

func TestResolveRootDiskGB(t *testing.T) {
	cases := []struct{ in, want int64 }{
		{0, 2}, {1, 2}, {2, 2}, {4, 4}, {8, 8}, {16, 16}, {32, 16},
	}
	for _, c := range cases {
		if got := resolveRootDiskGB(c.in); got != c.want {
			t.Fatalf("resolveRootDiskGB(%d) = %d, want %d", c.in, got, c.want)
		}
	}
}

func TestBaseBootAndExec(t *testing.T) {
	dir := t.TempDir()
	if err := Start(filepath.Join(dir, "data"), "", "", false); err != nil {
		t.Fatalf("Start: %v", err)
	}
	defer Close()

	out, err := Exec("uname -a && echo hello-mobile")
	if err != nil {
		t.Fatalf("Exec: %v", err)
	}
	if !strings.Contains(out, "aarch64") || !strings.Contains(out, "hello-mobile") {
		t.Fatalf("unexpected output: %q", out)
	}
}

func TestSnapshotPersistence(t *testing.T) {
	dir := t.TempDir()
	dataDir := filepath.Join(dir, "data")
	snapPath := filepath.Join(dir, "vm.snap")

	if err := Start(dataDir, "", "", false); err != nil {
		t.Fatalf("first Start: %v", err)
	}
	out, err := Exec("echo in-memory > /tmp/note.txt && echo on-host > /data/note.txt && cat /tmp/note.txt /data/note.txt")
	if err != nil {
		t.Fatalf("write files: %v", err)
	}
	if !strings.Contains(out, "in-memory") || !strings.Contains(out, "on-host") {
		t.Fatalf("unexpected write output: %q", out)
	}
	if err := SaveSnapshot(snapPath); err != nil {
		t.Fatalf("SaveSnapshot: %v", err)
	}
	if err := Close(); err != nil {
		t.Fatalf("Close: %v", err)
	}

	if err := Start(dataDir, "", snapPath, false); err != nil {
		t.Fatalf("restore Start: %v", err)
	}
	defer Close()
	out, err = Exec("cat /tmp/note.txt /data/note.txt")
	if err != nil {
		t.Fatalf("read files: %v", err)
	}
	if !strings.Contains(out, "in-memory") || !strings.Contains(out, "on-host") {
		t.Fatalf("persistence failed: %q", out)
	}
}
