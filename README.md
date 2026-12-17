# RADARIX for Android

**1.0.0-rc1** · Android 8.0 and later · `com.radarix.app` · release candidate

RADARIX organises public radio listings and plays authorised direct HTTPS audio. It does not receive RF signals, decrypt radio traffic, track responders or provide emergency alerts.

## Install

Download the RADARIX-debug artifact from a successful [Actions build](https://github.com/LANC3R-AU/RADARIX-ANDROID/actions), unzip it and use `adb install -r app-debug.apk` on a test device. Debug builds include LeakCanary and use development signing keys. A different signing key prevents an in-place upgrade. Uninstalling erases local data. For distribution, use a verified signed APK from [Releases](https://github.com/LANC3R-AU/RADARIX-ANDROID/releases) when available. Check SHA256SUMS before installing. An AAB is a publishing artifact.

## Listen and organise

- **Home** shows your startup selection, saved regions and recently opened channels. Selecting a startup channel never autoplays it. The player bar opens diagnostics and the sleep timer.
- **Directory** searches names, services, regions and mapped cities. Choose Australia, the USA, a state or territory, then a city or category. Regions without listed feeds show an empty result. Police, fire, rescue, ambulance, aviation, marine and amateur tags can overlap.
- **Broadcastify ↗** opens the provider’s page. Availability, authentication, advertising and playback are controlled by Broadcastify. A listed feed can be offline. We cannot report its real-time status without provider access.
- **+** saves an authorised direct HTTPS media URL, including supported MP3, AAC and HLS streams. Use a media endpoint, not a webpage. Avoid credentials and private tokens. Codec support varies by device. No sample streams are bundled. Direct stream status reflects actual Media3 events. Unplayed streams are marked unchecked.
- **Nearby** uses offline geography and a city picker. Optional approximate network location sorts supported listings by distance to the named city. Switch countries with the city picker. Pins never represent vehicles, personnel, transmitters or coverage.
- **Saved** includes favourites, custom streams and collections. Tap the heart to favourite. Use the three-dot menu to add or remove collection membership, set the startup selection or delete a direct stream. Collections disappear when empty.
- **History** lists up to 40 distinct direct streams that played or provider pages opened, most recent first. Clear it independently of favourites.
- **Settings** offers light, dark and AMOLED themes, retry preferences, 5/15/30-second forward buffer targets, diagnostics and local deletion. JSON export includes preferences, saved regions and the selected stream ID. Import validates settings and drops an unknown startup ID. URLs, collections and history are excluded.

## Android integrations

Direct streams use Media3 audio focus, noisy-route pause, platform audio routing, a media notification and media session. Bluetooth and lock-screen controls depend on the device. Android Auto can browse saved direct streams on supported hosts subject to review. The widget and Quick Settings tile toggle playback, falling back to the selected startup stream or first saved stream. Add them using Android’s widget picker or tile editor. Set a sleep timer from the player. On eligible failures the service retries after 1, 2, 4, 8, 16 and 30 seconds. A stable 30 seconds resets the budget. Stop clears the selection in the player and cancels retries and sleep.

Deep links open screens without accepting stream URLs or auto-playing audio. Try `radarix://browse?region=Australia`, `radarix://saved` or `radarix://player`.

## Build and verify

Install JDK 17, Gradle 8.9, Android SDK platform 35, platform tools and build tools 34.0.0. Set ANDROID_HOME or sdk.dir in local.properties. From the repository root run:

```sh
gradle test lintDebug assembleDebug assembleRelease bundleRelease runtimeInventory
python3 scripts/check-dependencies.py
gradle connectedDebugAndroidTest
```

The last command requires an emulator or attached Android device. Release outputs in app/build/outputs are unsigned locally. OSV receives the public Maven coordinates of resolved release dependencies. Results only cover published advisories for those coordinates.

## Architecture

RadarApp constructs application-scoped dependencies. RadioModel receives the repository and engine by constructor injection. Compose observes StateFlows with lifecycle-aware collection. Room stores local library records and collection membership, and Preferences DataStore owns settings. Storage migrates v0.1/v0.2 preferences on first access. Android Keystore AES-GCM protects direct URLs, bound to their media IDs. RadioService extends MediaLibraryService (a MediaSessionService) and owns ExoPlayer independently of activity lifetime. No hosted RADARIX backend is required.

[Directory and licensing](docs/PROVIDERS.md) · [Deployment and QA](docs/DEPLOYMENT.md) · [Privacy](docs/PRIVACY.md) · [Terms](docs/TERMS.md) · [Acknowledgements](docs/NOTICES.md) · [Store draft](docs/STORE.md) · [Changes](CHANGELOG.md)
