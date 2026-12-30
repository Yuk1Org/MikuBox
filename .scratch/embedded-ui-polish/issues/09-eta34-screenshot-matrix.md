# Ticket 09: Host Gates & `eta34` Visual Screenshot Matrix

Type: task
Status: blocked
Blocked by: 01, 02, 03, 04, 05, 06, 07, 08
Spec: `.scratch/embedded-ui-polish/spec.md`
Wave: 3

## Scope
No product code edits planned unless visual inspection finds a real layout defect (in which case fix minimally with a TDD slice and re-capture).

## Verification Matrix
1. **Host Gates**:
   - `python3 tools/locale-coverage.py --ci`
   - `./gradlew :app:testDebugUnitTest --no-daemon --console=plain` (all tests pass, 0 failures/errors/skips)
   - `./gradlew :app:lintDebug --no-daemon --console=plain` (0 errors)
   - `./gradlew :app:assembleDebug :app:assembleDebugAndroidTest --no-daemon --console=plain` (all 3 ABIs + androidTest APK)
2. **`eta34` Screenshot Matrix** (read-only emulator, CheckJNI enabled, cleaned up afterwards):
   Capture PNG screenshots across **light, dark, AMOLED (True Black), narrow width (`320dp`), and landscape**:
   1. QR export BottomSheet — short profile name and long profile name
   2. Custom color picker dialog (showing wheel, brightness bar, live HEX preview card)
   3. Share config BottomSheet — clipboard row visible and hidden
   4. More menu BottomSheet — collapsed, expanded, and with traffic/test rows hidden
   5. URL-test progress dialog — 0 rows and scrollable list
   6. Script editor and visual-editor field dialog — English and Chinese
   7. Font picker and indicator style BottomSheets
   8. QR scanner with flashlight button visible
3. **Pass Criteria**:
   - Zero clipped QR modules, white quiet-zone frame visible on light/dark/AMOLED
   - Zero unreachable/clipped buttons on `320dp` narrow width and landscape
   - Zero square outer corners on collapsed/shortened More menu groups
   - Zero untranslated Chinese titles in English locale editor dialogs
   - All bottom sheets & scanner controls clear of status/nav bars and IME
   - Zero JNI errors, FATAL, native crashes, or ANRs
   - All screenshots visually inspected and archived in a temp evidence dir with SHA-256 manifest
