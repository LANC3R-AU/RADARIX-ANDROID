# Changelog

## 1.0.0-rc1

- Introduced a ViewModel, constructor injection, lifecycle-aware Flows, Room and DataStore. Migrated prior preferences and protected saved stream URLs with Android Keystore.
- Added dashboard, player, adaptive layouts, light and AMOLED options, collections, startup selection, saved regions, settings transfer and deletion.
- Added Rescue tagging, offline city discovery and optional approximate location. Locations are public city references.
- Added Media3 library browsing, adjustable forward buffering, sleep timer, session diagnostics, Quick Settings tile, playback widget, splash screen, adaptive icon and screen deep links.
- Added release shrinking, bundles, OSV inventory checks, Android emulator jobs and APK/AAB signing with checksums. Pinned patched Guava for GHSA-xxph-c9ww-hj94.
- Documented privacy, terms, provider rights, deployment, QA and store copy. Provider-managed streams remain external.

## 0.2.0

- Rebuilt the interface with Compose and Material 3, dark surfaces and teal controls.
- Added searchable Australian and US Broadcastify links with region and category filters. Listening on these pages stays with the provider.
- Added saved direct HTTPS streams, favourites, recent playback and page visits. Migrated the previous saved URL when valid.
- Moved direct playback to a Media3 session service with background and lock-screen controls, reconnection and diagnostics.
- Added JVM tests, pull request APK builds and tagged releases with signing and checksums.

## 0.1.0

- Initial Android player with a saved HTTPS stream and foreground play, pause and stop controls.
