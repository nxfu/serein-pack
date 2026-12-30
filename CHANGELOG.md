# Changelog

All notable changes to the Serein module for Mochy are documented in this file.

## [1.0.4] - 2026-12-30

- Replaced the module icon with the updated `serein-module.png` artwork (and regenerated zip `icon.png` and `banner.png`).
- Simplified link input placeholders to `/addon/ephemera/`, `/addon/tidal/`, `/addon/amazon-music/`, `/addon/apple-music/`, and `/addon/qobuz/`.
- Added `category: "sources"` and `flairs: ["Lossless", "Hi-Res"]` to `manifest.json`.
- Split `SereinModule` into focused source files (`SereinProviders`, `SereinModels`, `SereinCodec`, `SereinModule`) with bounded in-memory caches and Gradle manifest validation (`validateModuleManifest`).
- Added GPL-3.0 `LICENSE`, `CONTRIBUTING.md`, `CHANGELOG.md`, and standalone CI workflow.

## [1.0.3] - 2026-12-30

- Added per-addon enable toggles in fallback order (only Ephemera enabled by default; TIDAL, Amazon Music, Apple Music, and Qobuz disabled by default).
- Preserved saved links in encrypted module storage when toggling addons off.

## [1.0.2] - 2026-12-30

- Added Serein origins, media relay, and TIDAL/Qobuz/Amazon/Apple CDN hosts to `manifest.json` `domains` (32 exact HTTPS hosts).
- Persisted configured fields across Mochy sandbox restarts (`attach()` restore + `onFields()` save).

## [1.0.1] - 2026-12-30

- Added `addon.serein.gaury.dev` to allowed hosts and `manifest.json` `domains`.
- Implemented `ModuleArt` so Mochy displays Serein's icon over the bridge.

## [1.0.0] - 2026-12-30

- Initial release with multi-provider Serein addon link fields, dynamic quality/mix mapping, `TrackMatcher` matching, stale-ticket eviction, and token-safe diagnostics.
