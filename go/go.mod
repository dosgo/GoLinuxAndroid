module golinuxandroid

go 1.26.0

require github.com/goccy/go-linux v0.1.1

// Android patches and SMP JIT support.
replace github.com/goccy/go-linux => github.com/dosgo/go-linux v0.1.2-dosgo.1.0.20261223080000-a4b0fdc762da

require (
	github.com/goccy/linuxwasm2go v0.4.0 // indirect
	golang.org/x/mobile v0.0.0-20261210021432-8278c22f72ca // indirect
)
