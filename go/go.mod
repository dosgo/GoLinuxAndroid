module golinuxandroid

go 1.26.0

require github.com/goccy/go-linux v0.1.1

// Local patch in internal/hostfs/dir.go:
// - Link falls back to a copy when the host denies hard links (Android app storage)
// - Create restores the guest's requested file mode (Android umask 077)
replace github.com/goccy/go-linux => ./third_party/go-linux

require (
	github.com/goccy/linuxwasm2go v0.1.0 // indirect
	golang.org/x/mobile v0.0.0-20261210021432-8278c22f72ca // indirect
)
