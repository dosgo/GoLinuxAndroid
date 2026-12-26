module golinuxandroid

go 1.26.0

require github.com/goccy/go-linux v0.1.1

// Android patches and SMP JIT support.
replace github.com/goccy/go-linux => github.com/dosgo/go-linux v0.1.2-dosgo.1.0.20261226102639-15ec39839334

// Locally built unkernel bundle with CONFIG_BPF_SYSCALL=y (build/linuxwasm2go,
// generated from pithings/unkernel x86-exp + CONFIG_BPF_SYSCALL=y).
replace github.com/goccy/linuxwasm2go => ../build/linuxwasm2go

require (
	github.com/goccy/linuxwasm2go v0.5.0 // indirect
	golang.org/x/mobile v0.0.0-20261210021432-8278c22f72ca // indirect
)
