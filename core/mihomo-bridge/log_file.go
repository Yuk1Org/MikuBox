package main

import (
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"
	"unicode/utf8"

	"github.com/sirupsen/logrus"
)

// Keep up to 1 MiB across the active core.log and the previous core.log.1 so
// neither a size rollover nor an immediate reconnect wipes the failing session.
const coreLogMaxBytes = 512 << 10

const coreLogBackupSuffix = ".1"

// Values match Android's android_LogPriority enum (VERBOSE=2 .. FATAL=7).
const (
	androidLogVerbose = 2
	androidLogDebug   = 3
	androidLogInfo    = 4
	androidLogWarn    = 5
	androidLogError   = 6
	androidLogFatal   = 7
)

type rotatingCoreLog struct {
	mu   sync.Mutex
	path string
	file *os.File
	size int64
}

var coreLog rotatingCoreLog

func openLogFileNoFollow(path string) (*os.File, error) {
	if err := os.Remove(path); err != nil && !errors.Is(err, os.ErrNotExist) {
		return nil, err
	}
	return os.OpenFile(path, os.O_CREATE|os.O_WRONLY|os.O_EXCL|syscall.O_NOFOLLOW|syscall.O_CLOEXEC, 0o600)
}

func (l *rotatingCoreLog) open(path string) error {
	l.mu.Lock()
	defer l.mu.Unlock()
	if info, err := os.Lstat(path); err == nil && info.IsDir() {
		return fmt.Errorf("log path %q is a directory", path)
	}
	// Open and verify the replacement file before closing or rotating the active
	// log so a bad path or permission error never destroys the current session log.
	tmpPath := filepath.Join(filepath.Dir(path), "."+filepath.Base(path)+".new")
	file, err := openLogFileNoFollow(tmpPath)
	if err != nil {
		return err
	}
	if l.file != nil {
		_ = l.file.Close()
		l.file = nil
		l.size = 0
	}
	if info, err := os.Lstat(path); err == nil && !info.IsDir() && info.Size() > 0 {
		_ = os.Rename(path, path+coreLogBackupSuffix)
	}
	if err := os.Rename(tmpPath, path); err != nil {
		_ = file.Close()
		_ = os.Remove(tmpPath)
		return err
	}
	l.path = path
	l.file = file
	l.size = 0
	return nil
}

func (l *rotatingCoreLog) write(p []byte) {
	l.mu.Lock()
	defer l.mu.Unlock()
	if l.file == nil || len(p) == 0 {
		return
	}
	if int64(len(p)) > coreLogMaxBytes {
		const suffix = "... (truncated)\n"
		keep := coreLogMaxBytes - len(suffix)
		if keep < 0 {
			keep = 0
		}
		for keep > 0 && !utf8.RuneStart(p[keep]) {
			keep--
		}
		truncated := make([]byte, 0, keep+len(suffix))
		truncated = append(truncated, p[:keep]...)
		truncated = append(truncated, suffix...)
		p = truncated
	}
	if l.size+int64(len(p)) > coreLogMaxBytes && l.size > 0 {
		_ = l.file.Close()
		_ = os.Rename(l.path, l.path+coreLogBackupSuffix)
		file, err := openLogFileNoFollow(l.path)
		if err != nil {
			l.file = nil
			l.size = 0
			return
		}
		l.file = file
		l.size = 0
	}
	if n, err := l.file.Write(p); err == nil {
		l.size += int64(n)
	}
}

func (l *rotatingCoreLog) close() {
	l.mu.Lock()
	defer l.mu.Unlock()
	if l.file != nil {
		_ = l.file.Close()
		l.file = nil
		l.size = 0
	}
}

func androidPriorityForLogrus(level logrus.Level) int {
	switch level {
	case logrus.PanicLevel, logrus.FatalLevel:
		return androidLogFatal
	case logrus.ErrorLevel:
		return androidLogError
	case logrus.WarnLevel:
		return androidLogWarn
	case logrus.InfoLevel:
		return androidLogInfo
	case logrus.DebugLevel:
		return androidLogDebug
	default:
		return androidLogVerbose
	}
}

func logrusLevelChar(level logrus.Level) byte {
	switch level {
	case logrus.PanicLevel, logrus.FatalLevel:
		return 'F'
	case logrus.ErrorLevel:
		return 'E'
	case logrus.WarnLevel:
		return 'W'
	case logrus.InfoLevel:
		return 'I'
	case logrus.DebugLevel:
		return 'D'
	default:
		return 'V'
	}
}

func formatCoreLogMessage(entry *logrus.Entry) string {
	var b strings.Builder
	b.WriteString(strings.TrimRight(entry.Message, "\r\n"))
	if len(entry.Data) > 0 {
		keys := make([]string, 0, len(entry.Data))
		for k := range entry.Data {
			keys = append(keys, k)
		}
		sort.Strings(keys)
		for _, k := range keys {
			fmt.Fprintf(&b, " %s=%v", k, entry.Data[k])
		}
	}
	return b.String()
}

var coreLogLoc atomic.Pointer[time.Location]

func coreLogLocation() *time.Location {
	if loc := coreLogLoc.Load(); loc != nil {
		return loc
	}
	return time.Local
}

const maxTimezoneOffsetSeconds = 18 * 3600

func clampTimezoneOffset(offsetSeconds int) int {
	if offsetSeconds > maxTimezoneOffsetSeconds {
		return maxTimezoneOffsetSeconds
	}
	if offsetSeconds < -maxTimezoneOffsetSeconds {
		return -maxTimezoneOffsetSeconds
	}
	return offsetSeconds
}

// setCoreLogTimezoneOffset configures the UTC offset (in seconds east of UTC)
// used when formatting persisted core.log timestamps.
func setCoreLogTimezoneOffset(offsetSeconds int) {
	offsetSeconds = clampTimezoneOffset(offsetSeconds)
	coreLogLoc.Store(time.FixedZone(formatTimezoneOffsetName(offsetSeconds), offsetSeconds))
}

func formatTimezoneOffsetName(offsetSeconds int) string {
	offsetSeconds = clampTimezoneOffset(offsetSeconds)
	if offsetSeconds == 0 {
		return "UTC"
	}
	sign := '+'
	abs := offsetSeconds
	if abs < 0 {
		sign = '-'
		abs = -abs
	}
	hours := abs / 3600
	minutes := (abs % 3600) / 60
	return fmt.Sprintf("UTC%c%02d:%02d", sign, hours, minutes)
}

func formatCoreLogEntry(entry *logrus.Entry) string {
	ts := entry.Time.In(coreLogLocation()).Format("01-02 15:04:05.000")
	lvl := logrusLevelChar(entry.Level)
	return fmt.Sprintf("%s %c/%s: %s\n", ts, lvl, "MikuBox", formatCoreLogMessage(entry))
}
