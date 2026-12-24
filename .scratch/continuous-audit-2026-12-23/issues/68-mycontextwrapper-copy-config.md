# 68: Copy Configuration instead of mutating base context in MyContextWrapper.wrap

Type: task
Status: resolved
Blocked by: none

## What to build

`MyContextWrapper.wrap()` mutates `context.resources.configuration` in place
before calling `createConfigurationContext(configuration)`. Wrapping a context
for a widget or service locale update silently alters the caller's own
`Configuration` object.

Create a defensive copy via `Configuration(res.configuration)` before applying
the requested locale.

## Acceptance criteria

- [x] `MyContextWrapper.wrap(context, Locale.FRENCH)` returns a context configured with French locale.
- [x] The original `context.resources.configuration.locales[0]` remains unchanged.
- [x] `MyContextWrapperTest` passes.

## Answer

- RED: `MyContextWrapperTest.wrapAppliesRequestedLocaleWithoutMutatingCallerConfiguration`
  failed with `expected:<en> but was:<fr>`.
- GREEN: Copied `Configuration(res.configuration)` before applying the locale
  in `MyContextWrapper.wrap()`. `MyContextWrapperTest` passed.
