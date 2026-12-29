// Command gotest is a small linux/arm64 harness that boots the same go-linux
// machine logic as the Android app, writes a file through the guest ext4
// driver to the shared root disk, syncs and closes the VM.
package main

import (
	"fmt"
	"os"

	mobile "golinuxandroid/mobile"
)

func main() {
	if len(os.Args) < 3 {
		fmt.Fprintln(os.Stderr, "usage: gotest <dataDir> <imagePath> [writePath] [writeText]")
		os.Exit(2)
	}
	dataDir := os.Args[1]
	imagePath := os.Args[2]
	writePath := "/root/golinux-rk-test.txt"
	writeText := "go-linux rk test"
	if len(os.Args) > 3 {
		writePath = os.Args[3]
	}
	if len(os.Args) > 4 {
		writeText = os.Args[4]
	}

	if err := mobile.StartWithJITOptions(dataDir, imagePath, true, 1024, 8, 4, "BasicBlockJIT"); err != nil {
		fmt.Fprintln(os.Stderr, "start failed:", err)
		os.Exit(1)
	}
	fmt.Println("started; notice:", mobile.TakeNotice())
	fmt.Println("diskPersistent:", mobile.DiskPersistent())
	fmt.Println("isRunning:", mobile.IsRunning())

	out, err := mobile.Exec("uname -a; mount | grep -E 'wdb|overlay' | head -3; echo '" + writeText + "' > " + writePath + " && sync && cat " + writePath)
	fmt.Println("--- exec output ---")
	fmt.Println(out)
	if err != nil {
		fmt.Println("exec err:", err)
	}
	fmt.Println("syncDisk:", mobile.SyncDisk())
	fmt.Println("close:", mobile.Close())
	fmt.Println("isRunning after close:", mobile.IsRunning())
}
