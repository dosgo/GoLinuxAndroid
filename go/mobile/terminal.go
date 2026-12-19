package mobile

import (
	"context"
	"fmt"
	"io"
	"net"
	"os"
	"path/filepath"
	"sync"
	"time"

	linux "github.com/goccy/go-linux"
)

var (
	termMu  sync.Mutex
	termSrv *terminalServer
)

// terminalServer gives the app's terminal view interactive guest shells. The
// app's native bridge executable connects to the Unix socket at path and
// relays bytes between it and the TerminalView's PTY; each connection runs
// one `sh` on a PTY of the guest. Closing the connection hangs the shell up.
type terminalServer struct {
	ln     net.Listener
	path   string
	vm     *linux.Machine
	mu     sync.Mutex
	conns  map[net.Conn]struct{}
	cmds   map[*linux.Cmd]struct{}
	rows   int
	cols   int
	closed bool
}

// StartTerminalSocket listens on a Unix socket at path (in the app's private
// files directory) and starts one guest shell per connection. It returns nil
// when the server is already running for the current machine. The server is
// closed when the machine stops or StopTerminal is called.
func StartTerminalSocket(path string) error {
	if path == "" {
		return fmt.Errorf("terminal socket path is empty")
	}
	mu.Lock()
	defer mu.Unlock()
	if vm == nil {
		return fmt.Errorf("linux machine is not running")
	}
	termMu.Lock()
	defer termMu.Unlock()
	if termSrv != nil && !termSrv.closed && termSrv.vm == vm && termSrv.path == path {
		return nil
	}
	if termSrv != nil {
		termSrv.close()
		termSrv = nil
	}
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		return fmt.Errorf("terminal socket dir: %w", err)
	}
	_ = os.Remove(path)
	ln, err := net.Listen("unix", path)
	if err != nil {
		return fmt.Errorf("listen terminal: %w", err)
	}
	if err := os.Chmod(path, 0o600); err != nil {
		_ = ln.Close()
		_ = os.Remove(path)
		return fmt.Errorf("terminal socket mode: %w", err)
	}
	ts := &terminalServer{
		ln:    ln,
		path:  path,
		vm:    vm,
		conns: make(map[net.Conn]struct{}),
		cmds:  make(map[*linux.Cmd]struct{}),
		rows:  24,
		cols:  80,
	}
	termSrv = ts
	go ts.accept()
	return nil
}

// ResizeTerminal tells every guest shell the new window size in character
// cells. The size is remembered for shells started later.
func ResizeTerminal(rows, cols int64) error {
	if rows <= 0 || cols <= 0 {
		return nil
	}
	termMu.Lock()
	ts := termSrv
	termMu.Unlock()
	if ts == nil {
		return nil
	}
	ts.mu.Lock()
	ts.rows, ts.cols = int(rows), int(cols)
	cmds := make([]*linux.Cmd, 0, len(ts.cmds))
	for c := range ts.cmds {
		cmds = append(cmds, c)
	}
	ts.mu.Unlock()
	for _, c := range cmds {
		_ = c.Resize(int(rows), int(cols))
	}
	return nil
}

// StopTerminal closes the terminal server and every shell on it.
func StopTerminal() {
	closeTerminalServer()
}

func closeTerminalServer() {
	termMu.Lock()
	ts := termSrv
	termSrv = nil
	termMu.Unlock()
	if ts != nil {
		ts.close()
	}
}

func (ts *terminalServer) close() {
	ts.mu.Lock()
	if !ts.closed {
		ts.closed = true
		_ = ts.ln.Close()
		for c := range ts.conns {
			_ = c.Close()
		}
	}
	ts.mu.Unlock()
	_ = os.Remove(ts.path)
}

func (ts *terminalServer) accept() {
	for {
		c, err := ts.ln.Accept()
		if err != nil {
			return
		}
		ts.mu.Lock()
		if ts.closed {
			ts.mu.Unlock()
			_ = c.Close()
			return
		}
		ts.conns[c] = struct{}{}
		rows, cols := ts.rows, ts.cols
		ts.mu.Unlock()
		go ts.serve(c, rows, cols)
	}
}

func (ts *terminalServer) serve(c net.Conn, rows, cols int) {
	defer func() {
		_ = c.Close()
		ts.mu.Lock()
		delete(ts.conns, c)
		ts.mu.Unlock()
	}()
	cmd := ts.vm.Command("sh", "-c", "if [ -x /bin/bash ]; then exec /bin/bash; else exec /bin/sh; fi")
	cmd.Dir = "/root"
	cmd.Env = []string{"TERM=xterm-256color", "LANG=C.UTF-8", `PS1=\u@\h:\w\$ `}
	cmd.Terminal = &linux.Terminal{Rows: rows, Cols: cols, Term: "xterm-256color"}
	stdin, err := cmd.StdinPipe()
	if err != nil {
		return
	}
	stdout, err := cmd.StdoutPipe()
	if err != nil {
		return
	}
	if err := cmd.Start(context.Background()); err != nil {
		_, _ = c.Write([]byte("\r\n[terminal] " + err.Error() + "\r\n"))
		return
	}
	ts.mu.Lock()
	ts.cmds[cmd] = struct{}{}
	ts.mu.Unlock()
	outDone := make(chan struct{})
	go func() {
		defer close(outDone)
		_, _ = io.Copy(c, stdout)
	}()
	_, _ = io.Copy(stdin, c)
	ts.mu.Lock()
	delete(ts.cmds, cmd)
	ts.mu.Unlock()
	// The bridge went away: hang the shell up (and make sure it dies even if
	// something in it ignores SIGHUP).
	_ = cmd.Signal(linux.SIGHUP)
	_ = stdin.Close()
	go func() {
		time.Sleep(2 * time.Second)
		_ = cmd.Signal(linux.SIGKILL)
	}()
	_ = cmd.Wait()
	<-outDone
}
