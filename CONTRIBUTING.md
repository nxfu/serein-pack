# Contributing

Thanks for helping improve **Serein for Mochy**.

## Prerequisites

- JDK 21
- Android SDK (`compileSdk 35`, `buildTools 36.0.0`)
- A local checkout of [`realidkroo/Mochy-Music`](https://github.com/realidkroo/Mochy-Music) passed via `-PmochyDir=/path/to/Mochy-Music` or `MOCHY_DIR` (defaults to `../clients-latest/Mochy-Music`)

## Checks

```sh
./gradlew :module:test :zip:check :zip:moduleZipDebug
```

## Guidelines

- Keep `module/` free of Android dependencies so it stays testable on the JVM.
- Follow the existing style: concise one-line lowercase comments explaining *why*, explicit visibility (`internal`/`private`), and small focused files.
- Never commit keystores, passwords, `keystore.properties`, personal addon URLs, or tokens. Never log raw addon URLs.
- Keep `module.apk` single-DEX, without native `.so` libraries, and with R8 disabled so Mochy's bridge loader resolves `ModuleSide` and `SereinModule` by name.
- Keep `zip/src/main/module/manifest.json` as the single source of truth for `version` (and bump `moduleVersionCode` in `gradle.properties` for each release). Keep `"id": "serein"` unchanged across releases.
- Add or update unit tests in `module/src/test/` for behavior changes.
