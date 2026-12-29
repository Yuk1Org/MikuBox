//go:build android

package main

import (
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"

	"golang.org/x/sys/unix"
)

// Use the same start path as MihomoStart. Each case has its own process because
// stderr is process-wide, and still restores fd 2 before the helper exits.
func TestQ1AndroidStartRedirectsStderr(t *testing.T) {
	if scenario := os.Getenv("Q1_ANDROID_STDERR_CASE"); scenario != "" {
		checkAndroidStartStderr(t, scenario)
		return
	}
	for _, scenario := range []string{"symlink", "regular_rotation"} {
		t.Run(scenario, func(t *testing.T) {
			cmd := exec.Command(os.Args[0], "-test.run=^TestQ1AndroidStartRedirectsStderr$", "-test.v")
			cmd.Env = append(os.Environ(), "Q1_ANDROID_STDERR_CASE="+scenario)
			out, err := cmd.CombinedOutput()
			if err != nil {
				t.Fatalf("Android start stderr helper failed: %v\n%s", err, out)
			}
			t.Logf("%s", out)
		})
	}
}

func checkAndroidStartStderr(t *testing.T, scenario string) {
	savedFD, err := unix.Dup(2)
	if err != nil {
		t.Fatal(err)
	}
	saved := os.NewFile(uintptr(savedFD), "saved-stderr")
	originalInfo, err := saved.Stat()
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() {
		if err := unix.Dup2(savedFD, 2); err != nil {
			t.Errorf("restore stderr: %v", err)
		}
		if restored, err := os.Stderr.Stat(); err != nil || !os.SameFile(originalInfo, restored) {
			t.Errorf("stderr was not restored: %v", err)
		}
		_ = saved.Close()
	})

	dir := t.TempDir()
	originalTarget := filepath.Join(dir, "original-stderr.log")
	const originalText = "original stderr target must be unchanged\n"
	if err := os.WriteFile(originalTarget, []byte(originalText), 0o600); err != nil {
		t.Fatal(err)
	}
	original, err := os.OpenFile(originalTarget, os.O_WRONLY|os.O_APPEND, 0)
	if err != nil {
		t.Fatal(err)
	}
	defer original.Close()
	if err := unix.Dup2(int(original.Fd()), 2); err != nil {
		t.Fatal(err)
	}

	path := filepath.Join(dir, "core-stderr.log")
	victim := filepath.Join(dir, "victim.txt")
	const victimText = "untouched symlink victim\n"
	const previousText = "previous session stderr\n"
	if err := os.WriteFile(victim, []byte(victimText), 0o644); err != nil {
		t.Fatal(err)
	}
	if scenario == "symlink" {
		if err := os.Symlink(victim, path); err != nil {
			t.Fatal(err)
		}
	} else if err := os.WriteFile(path, []byte(previousText), 0o644); err != nil {
		t.Fatal(err)
	}

	if _, err := start("mode: rule\nrules:\n  - MATCH,DIRECT\n", dir, -1, "", ""); err != nil {
		t.Fatalf("start: %v", err)
	}
	t.Cleanup(func() { shutdownCore(); coreLog.close() })
	info, err := os.Lstat(path)
	if err != nil {
		t.Fatal(err)
	}
	if !info.Mode().IsRegular() || info.Mode().Perm() != 0o600 {
		t.Fatalf("stderr path mode = %v, want regular 0600", info.Mode())
	}
	fdInfo, err := os.Stderr.Stat()
	if err != nil || !os.SameFile(info, fdInfo) {
		t.Fatalf("fd 2 does not refer to the new stderr file: %v", err)
	}
	target, err := os.Readlink("/proc/self/fd/2")
	if err != nil || target != path {
		t.Fatalf("fd 2 target = %q, want %q: %v", target, path, err)
	}
	const panicText = "runtime stderr descriptor probe\n"
	if n, err := unix.Write(2, []byte(panicText)); err != nil || n != len(panicText) {
		t.Fatalf("write fd 2: n=%d err=%v", n, err)
	}
	if data, err := os.ReadFile(path); err != nil || !strings.Contains(string(data), panicText) {
		t.Fatalf("fd 2 write did not reach fresh stderr: %q %v", data, err)
	}
	if data, err := os.ReadFile(victim); err != nil || string(data) != victimText {
		t.Fatalf("victim changed: %q %v", data, err)
	}
	if data, err := os.ReadFile(originalTarget); err != nil || string(data) != originalText {
		t.Fatalf("previous fd 2 target changed: %q %v", data, err)
	}
	backup := path + coreLogBackupSuffix
	if scenario == "symlink" {
		if _, err := os.Lstat(backup); !os.IsNotExist(err) {
			t.Fatalf("planted symlink was retained as a backup: %v", err)
		}
	} else if data, err := os.ReadFile(backup); err != nil || string(data) != previousText {
		t.Fatalf("previous stderr was not rotated intact: %q %v", data, err)
	}
	t.Logf("%s: fd 2 targets fresh regular 0600 stderr, victim and prior fd target unchanged, rotation checked", scenario)
}
