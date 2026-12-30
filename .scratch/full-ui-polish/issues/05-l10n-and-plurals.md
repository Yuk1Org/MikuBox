# Ticket 05: Localization Cleanup, Key Leaks & Plurals

Type: task
Status: resolved
Wave: 1

## Scope

Owned files only. Base `main` @ `e84c17b`.

- Chinese runtime titles in `values-zh-rCN/mihomo_runtime_settings.xml`
- `profile_editor_items` / `profile_editor_fields` plurals and `VisualConfigEditor` callers
- Hardcoded DNS category title, banner author summary, and VLESS `none` check
- Indonesian/Russian DNS titles that leaked `· dns.*` keys inside owned `strings.xml`

Out of scope and left unchanged: default and Chinese `mihomo_settings_strings.xml` still append `· dns.*` keys. Those files were not owned.

## Decisions

- `activity_server_vless.xml` keeps `android:text="none"`. `ServerVlessActivity` reads `et_security` into `config.method` and saves that text. `VlessFmt` defaults encryption to `none` and writes `encryption=none` on the wire. This is a protocol value, not a display label.
- Banner author summary is shown directly. `CustomBannerPreference` does not overwrite `uwu_mikubox_author_summary`. The hardcoded handle moved to `uwu_mikubox_author_summary` with `translatable="false"`.
- `profile_editor_fields` is also formatted from `value.size`, so a one-field map rendered `1 fields`. It was converted to plurals with the items key.
- Chinese `one`/`other` and Indonesian `one`/`other` use the same wording because those locales do not inflect the noun. Russian uses `one`/`few`/`many`/`other`.

## TDD

Red, after the VLESS layout helper was corrected so the protocol assertion could run:

```
L10nAndPluralsTest > indonesianAndRussianDnsTitlesDoNotLeakStorageKeys FAILED
    java.lang.AssertionError: id DNS title leaks key: Algoritma cache DNS · dns.cache-algorithm
L10nAndPluralsTest > profileEditorItemsUseLocalePlurals FAILED
    java.lang.AssertionError: profile_editor_items must be a plurals resource in en
L10nAndPluralsTest > visualConfigEditorBindsSingularEntryAndField FAILED
    java.lang.AssertionError: Expected singular list summary, saw [Configuration, Proxies, 1 entries, , custom, 1 fields, , Add field, Visual changes reformat YAML and remove comments. Use YAML mode to edit the original text.]
L10nAndPluralsTest > profileEditorFieldsUseLocalePlurals FAILED
    java.lang.AssertionError: profile_editor_fields must be a plurals resource in en
L10nAndPluralsTest > dnsCategoryTitleUsesStringReference FAILED
    java.lang.AssertionError: expected:<2132017918> but was:<0>
L10nAndPluralsTest > bannerAuthorSummaryUsesStringReference FAILED
    java.lang.AssertionError: Author summary must be a string resource, was 0
L10nAndPluralsTest > chineseRuntimeTitlesDoNotLeakStorageKeys FAILED
    java.lang.AssertionError: Chinese title leaks dns.: 追加系统 DNS · dns.append-system
8 tests completed, 7 failed
```

`vlessEncryptionDefaultStaysProtocolValue` passed on that red run.

Green:

```
./gradlew :app:testDebugUnitTest --tests 'com.mikubox.mihomo.L10nAndPluralsTest'
BUILD SUCCESSFUL
L10nAndPluralsTest tests=8 failures=0 errors=0
```

## Verification

```
python3 tools/locale-coverage.py --ci
locale coverage OK
mikuray-ui values-in/values-ru/values-zh-rCN: 0 missing, 0 plurals-quantity, 0 placeholder
app values-in/values-ru/values-zh-rCN: 0 missing, 0 plurals-quantity, 0 placeholder

./gradlew :app:lintDebug
BUILD SUCCESSFUL
0 errors, 253 warnings

git diff --check
clean
```

Emulator was not run.

## Commit

SHA: b595513acade7ad3ab69d71864750a7905bee72b

