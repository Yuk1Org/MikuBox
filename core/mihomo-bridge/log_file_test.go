package main

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/sirupsen/logrus"
)

func TestLogrusPriorityMappingAndFormatting(t *testing.T) {
	cases := []struct {
		level logrus.Level
		prio  int
		char  byte
	}{
		{logrus.PanicLevel, androidLogFatal, 'F'},
		{logrus.FatalLevel, androidLogFatal, 'F'},
		{logrus.ErrorLevel, androidLogError, 'E'},
		{logrus.WarnLevel, androidLogWarn, 'W'},
		{logrus.InfoLevel, androidLogInfo, 'I'},
		{logrus.DebugLevel, androidLogDebug, 'D'},
		{logrus.TraceLevel, androidLogVerbose, 'V'},
	}
	for _, tc := range cases {
		if got := androidPriorityForLogrus(tc.level); got != tc.prio {
			t.Fatalf("level %s prio = %d, want %d", tc.level, got, tc.prio)
		}
		if got := logrusLevelChar(tc.level); got != tc.char {
			t.Fatalf("level %s char = %q, want %q", tc.level, got, tc.char)
		}
	}

	entry := &logrus.Entry{
		Time:    time.Date(2026, 12, 24, 13, 5, 6, 789_000_000, time.UTC),
		Level:   logrus.WarnLevel,
		Message: "[TUN] slow\n",
		Data:    logrus.Fields{"fd": 12, "elapsedMs": 45},
	}
	msg := formatCoreLogMessage(entry)
	if msg != "[TUN] slow elapsedMs=45 fd=12" {
		t.Fatalf("formatCoreLogMessage = %q", msg)
	}
	line := formatCoreLogEntry(entry)
	want := "12-24 13:05:06.789 W/MikuBox: [TUN] slow elapsedMs=45 fd=12\n"
	if line != want {
		t.Fatalf("formatCoreLogEntry = %q, want %q", line, want)
	}
}

func TestRotatingCoreLogPreservesPreviousSessionAndRotatesAtLimit(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "core.log")
	prevPath := path + coreLogBackupSuffix
	if err := os.WriteFile(path, []byte("previous-crash-session\n"), 0o644); err != nil {
		t.Fatal(err)
	}

	var lg rotatingCoreLog
	if err := lg.open(path); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(lg.close)

	prev, err := os.ReadFile(prevPath)
	if err != nil {
		t.Fatalf("expected previous session log to rotate into %s: %v", prevPath, err)
	}
	if string(prev) != "previous-crash-session\n" {
		t.Fatalf("unexpected rotated content: %q", string(prev))
	}

	chunk := strings.Repeat("a", 200*1024) + "\n"
	lg.write([]byte(chunk))
	lg.write([]byte(chunk))
	// Third write exceeds 512 KiB and must rotate the first two chunks to core.log.1.
	lg.write([]byte("newest-line\n" + chunk))

	rotated, err := os.ReadFile(prevPath)
	if err != nil {
		t.Fatal(err)
	}
	if !strings.HasPrefix(string(rotated), "aaa") {
		t.Fatalf("expected size-rotated content in core.log.1, got len=%d", len(rotated))
	}
	current, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	if !strings.HasPrefix(string(current), "newest-line\n") {
		t.Fatalf("expected newest entry in active core.log, got prefix %q", string(current[:min(len(current), 32)]))
	}
}
