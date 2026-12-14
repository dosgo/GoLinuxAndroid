//go:build !linux && !android

package mobile

func tuneHostThreads() string { return "" }
