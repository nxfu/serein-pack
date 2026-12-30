# Serein for Mochy

A standalone **Mochy Music** module (`serein.mochyymodule.zip`) that connects your personal Serein addon links in one place. Install the module once, toggle the addons you want, and paste or rotate your links directly inside its options without reinstalling.

## Features

- **Single install, multiple providers** — manage all five Serein addons with individual enable switches and link fields, tried in fallback order:

  | Priority | Addon | Toggle | Link field | Placeholder | Default |
  |---:|---|---|---|---|---|
  | 1 | Ephemera | `ephemeraEnabled` | `ephemeraUrl` | `/addon/ephemera/` | Enabled |
  | 2 | TIDAL | `tidalEnabled` | `tidalUrl` | `/addon/tidal/` | Disabled |
  | 3 | Amazon Music | `amazonEnabled` | `amazonUrl` | `/addon/amazon-music/` | Disabled |
  | 4 | Apple Music | `appleEnabled` | `appleUrl` | `/addon/apple-music/` | Disabled |
  | 5 | Qobuz | `qobuzEnabled` | `qobuzUrl` | `/addon/qobuz/` | Disabled |

- **Non-destructive toggles** — turning an addon off removes it from search/playback fallback while keeping its saved link in encrypted module storage.
- **Dynamic quality & mix selection** — offers `Auto`, `Hi-Res`, `Lossless`, `High`, and `Low`, plus `Stereo` / `Dolby Atmos`, automatically mapped to each connected addon's advertised `manifest.json` settings.
- **Stream-only** — implements `SourceModule`, `ModuleFields`, and `ModuleArt` (manifest declares `resources: ["search", "stream"]` and `category: "sources"`).
- **Resilient matching & playback** — uses Mochy's `TrackMatcher` with a ±5 s duration check, conserves search quota by stopping after the first query returns results, evicts stale cached matches (`404`/`410`), rejects encrypted or non-HTTPS streams, bounds in-memory caches, and persists saved fields across sandbox restarts.
- **Privacy** — personal addon URLs and tokens stay in Mochy's encrypted per-module storage and are never logged or shown in status or diagnostic output.

## Installing in Mochy

1. Download `serein.mochyymodule.zip` (from Releases or `zip/build/outputs/module/`).
2. In Mochy Music, go to **Settings → Modules → Add from a file** and pick `serein.mochyymodule.zip`.
3. Open **Serein → Options** and paste your personal link from one of the allowed HTTPS origins:
   - `https://addon.serein.gaury.dev`
   - `https://serein.gaury.dev`
   - `https://serein-alt.gaury.dev`

   Both bare URLs and URLs ending in `/manifest.json` are accepted.
4. Enable any additional addons you want in the fallback chain, toggle **Enable**, and optionally tap **Check server** or **Run the test**.

> **Note on community builds:** In Mochy's source, any `module.apk` not signed with Mochy's own release key runs inside Mochy's isolated Android sandbox process and requires enabling **Settings → Security & privacy → Allow untrusted script modules** before import. Officially signed builds run without that toggle.

## Allowed domains

`manifest.json` declares 32 exact HTTPS hosts covering Serein origins/media relays (`addon.serein.gaury.dev`, `api.serein.gaury.dev`, `serein.gaury.dev`, `serein-alt.gaury.dev`) along with TIDAL, Qobuz, Amazon Music, and Apple Music CDN/artwork hosts required by Mochy's stream loader.

## Building from source

### Prerequisites

- JDK 21
- Android SDK (`compileSdk 35`, `buildTools 36.0.0`)
- A sibling Mochy checkout at `../clients-latest/Mochy-Music` (override with `-PmochyDir=/path/to/Mochy-Music` or `MOCHY_DIR`)

### Commands

```sh
./gradlew :module:test :zip:check :zip:moduleZipRelease
```

Outputs:

- `zip/build/outputs/module/serein.mochyymodule.zip` (release)
- `zip/build/outputs/module/serein-debug.mochyymodule.zip` (debug, via `:zip:moduleZipDebug`)

### Versioning & signing

- `zip/src/main/module/manifest.json` is the single source of truth for `version` (`versionName` is read from it automatically). Bump `moduleVersionCode` in `gradle.properties` and `ModuleVersion` in `SereinModule.kt` alongside it for releases.
- Release signing reads `../signing/keystore.properties` (or `SEREIN_MOCHY_KEYSTORE_FILE`, `SEREIN_MOCHY_KEYSTORE_PASSWORD`, `SEREIN_MOCHY_KEY_ALIAS`, `SEREIN_MOCHY_KEY_PASSWORD`) at build time. No keystores or credentials are stored in this directory. Keep signing future releases with the same certificate so listeners retain their module identity and saved links across updates.

### Project layout

```text
mochy/
├── .github/workflows/ci.yml
├── CHANGELOG.md
├── CONTRIBUTING.md
├── LICENSE                 # GPL-3.0 (matching Mochy Music)
├── mochy-api/              # Compiles Mochy's modules/api contract
├── mochy-bridge/           # Compiles Mochy's modules/bridge IPC layer
├── module/                 # Pure Kotlin module (JVM-testable)
│   └── src/main/kotlin/dev/gaury/serein/mochy/
│       ├── SereinModule.kt     # Entry point, lifecycle, caches, resolution
│       ├── SereinProviders.kt  # Provider specs, host allowlist, URL normalization
│       ├── SereinModels.kt     # Internal data and result types
│       └── SereinCodec.kt      # JSON parsing, quality/mix mapping, stream builder
└── zip/                    # Android packer & manifest validator
    └── src/main/module/
        ├── manifest.json
        ├── icon.png
        └── banner.png
```

## Contributing & License

See [CONTRIBUTING.md](CONTRIBUTING.md) and [CHANGELOG.md](CHANGELOG.md). Licensed under the [GNU General Public License v3.0](LICENSE) to stay compatible with Mochy Music's `modules/api` and `modules/bridge`.
