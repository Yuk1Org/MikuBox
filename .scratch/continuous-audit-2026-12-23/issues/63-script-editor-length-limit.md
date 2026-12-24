# 63: Align script editor length filter with 256 KiB UTF-8 script limit

Type: task
Status: resolved
Blocked by: none

## What to build

`ScriptLibrary` and the Go bridge (`core/mihomo-bridge/script.go`) both allow
override scripts up to 256 KiB (`262144` UTF-8 bytes). However,
`AutomationPreferences.editScript()` applies `InputFilter.LengthFilter(128 * 1024)`,
which silently truncates valid 128–256 KiB ASCII scripts in the editor.

Define `ScriptLibrary.MAX_SCRIPT_BYTES = 256 * 1024`, reuse it in
`ScriptLibrary.validateContent()` and `AutomationPreferences.scriptEditorFilters()`,
and keep UTF-8 byte validation enforcing the 256 KiB cap for multi-byte input.

## Acceptance criteria

- [x] The script editor `InputFilter` allows a 200 KiB ASCII script without truncation (up to `ScriptLibrary.MAX_SCRIPT_BYTES`).
- [x] `ScriptLibrary.save()` accepts a 256 KiB ASCII script and rejects scripts exceeding 256 KiB UTF-8 bytes (including multi-byte CJK scripts shorter than 128k UTF-16 chars).
- [x] `AutomationScriptLimitTest` passes.

## Answer

- RED: `AutomationScriptLimitTest.scriptEditorAccepts200KiBAsciiAndCapsAt256KiB`
  truncated 200 KiB ASCII to 128 KiB (`expected:<204800> but was:<131072>`).
- GREEN: Added `ScriptLibrary.MAX_SCRIPT_BYTES = 256 * 1024` and reused it in
  `ScriptLibrary.validateContent()` and `AutomationPreferences.scriptEditorFilters()`.
  `AutomationScriptLimitTest` passed.
