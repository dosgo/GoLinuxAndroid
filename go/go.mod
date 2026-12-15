module golinuxandroid

go 1.26.0

require github.com/goccy/go-linux v0.1.1

// Android patches: ext4 root disk, shared 9p server, android/arm64 JIT.
replace github.com/goccy/go-linux => github.com/dosgo/go-linux v0.1.2-dosgo.1

require (
	github.com/goccy/linuxwasm2go v0.2.0 // indirect
	golang.org/x/mobile v0.0.0-20261210021432-8278c22f72ca // indirect
)
