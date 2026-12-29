//go:build android

package main

/*
#include <android/log.h>
#include <stdlib.h>

static void miku_log_write(int prio, const char* tag, const char* msg) {
	__android_log_write(prio, tag, msg);
}
*/
import "C"

import (
	"errors"
	"io"
	"os"
	"unsafe"

	"github.com/sirupsen/logrus"
	"golang.org/x/sys/unix"
)

const androidLogTag = "MikuBox"

type androidLogHook struct{}

func (androidLogHook) Levels() []logrus.Level {
	return logrus.AllLevels
}

func (androidLogHook) Fire(entry *logrus.Entry) error {
	logcatMsg := formatCoreLogMessage(entry)
	msg := C.CString(logcatMsg)
	tag := C.CString(androidLogTag)
	C.miku_log_write(C.int(androidPriorityForLogrus(entry.Level)), tag, msg)
	C.free(unsafe.Pointer(msg))
	C.free(unsafe.Pointer(tag))
	coreLog.write([]byte(formatCoreLogEntry(entry)))
	return nil
}

// setCoreLogFile rotates any previous session's core.log into core.log.1 and
// opens a fresh persisted log for the session that is starting.
func setCoreLogFile(path string) {
	_ = coreLog.open(path)
}

// Package initialization order guarantees the mihomo log package has already
// pointed logrus at stdout, so redirecting stdout to Discard and installing
// our hook preserves exact logrus severities without duplicate writes.
func init() {
	logrus.SetOutput(io.Discard)
	logrus.AddHook(androidLogHook{})
}

// setStderrFile redirects the process' stderr into [path].
//
// An Android app's stderr is /dev/null, so a Go panic or any other runtime
// abort inside the core would take the whole app down without a single line in
// logcat - the user just sees the app vanish. The runtime writes panics straight
// to the descriptor rather than through os.Stderr, so the file has to be dup'd
// over fd 2.
func setStderrFile(path string) {
	if info, err := os.Lstat(path); err == nil {
		if info.IsDir() {
			return
		}
		if info.Mode()&os.ModeSymlink != 0 {
			if err := os.Remove(path); err != nil {
				return
			}
		} else if info.Size() > 0 {
			_ = os.Rename(path, path+coreLogBackupSuffix)
		}
	}
	if err := os.Remove(path); err != nil && !errors.Is(err, os.ErrNotExist) {
		return
	}
	fd, err := unix.Open(path, unix.O_CREAT|unix.O_WRONLY|unix.O_EXCL|unix.O_NOFOLLOW|unix.O_CLOEXEC, 0o600)
	if err != nil {
		return
	}
	if fd != 2 {
		_ = unix.Dup2(fd, 2)
		_ = unix.Close(fd)
	}
}
