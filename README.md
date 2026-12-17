# RADARIX for Android

Version 0.2.0 · Android 8.0+ · `com.radarix.app`

Browse public radio listings and play authorised HTTPS audio. RADARIX does not receive RF, bypass encryption or record audio. Feed availability, delay and geographic restrictions vary. Use official sources for emergencies.

## Listen

- **Browse** includes 15 curated Broadcastify links in Australia and the USA. Search by channel, region or category. Choose a country or state and filter by Police, Fire, Ambulance, Aviation, Marine or Amateur. A mixed dispatch channel can appear in several categories.
- **Open Broadcastify** hands off to the provider. Its own player, terms, account requirements and ads apply. RADARIX does not obtain stream URLs or use a Broadcastify API. Directory entries are links, not a live availability report.
- **+ Stream** saves and plays a direct HTTPS audio or HLS URL you have permission to use. Use a direct media endpoint, not a web player. Avoid secrets and signed URLs. Names and URLs are stored in local app preferences. Android backup is disabled.
- Direct streams use Media3 background playback. Use the system media card or lock screen to pause or resume. Stop with the × on the player bar. Settings shows network validation, playback state and the last error. Automatic retries for network errors and ended streams back off from 1 to 30 seconds for up to six attempts, resetting after 30 seconds of playback.
- **Saved** lists hearted channels and all custom streams. Delete a custom stream here. **History** lists up to 40 distinct recent channels, counting provider page opens and direct streams that started playing. You can clear it independently.

Directory sources are the Broadcastify listings for [NSW](https://www.broadcastify.com/listen/stid/157), [Victoria](https://www.broadcastify.com/listen/stid/152), [Queensland](https://www.broadcastify.com/listen/stid/155), [South Australia](https://www.broadcastify.com/listen/stid/153) and [popular feeds](https://www.broadcastify.com/listen/top). Check the provider page before changing IDs in Channels.kt. Native playback of provider-managed feeds would require separate permission and an approved integration.

## Build and test

Use JDK 17, Gradle 8.9, Android SDK platform 35 and build tools 34.0.0. Set ANDROID_HOME or create local.properties with sdk.dir pointing to the SDK.

```sh
gradle test assembleDebug assembleRelease
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

On a device, check the provider handoff, save a permitted stream, lock the screen, test pause and resume, interrupt connectivity and restore it, then reopen the app to verify favourites, history and region. Updates require the same signing key. A debug build signed by another machine may require uninstalling the old app, which erases local data.

## Publish

Pull requests, main pushes and manual runs produce a debug APK artifact. For production, keep a backup of the original signing key and configure GitHub Actions repository secrets.

| Secret | Value |
| --- | --- |
| ANDROID_KEYSTORE_BASE64 | Base64 of the release keystore |
| ANDROID_STORE_PASSWORD | Keystore password |
| ANDROID_KEY_ALIAS | Signing key alias |
| ANDROID_KEY_PASSWORD | Key password |

After merging, push a matching version tag (for this version, `v0.2.0`) on the reviewed commit. Protect release tags and allow the workflow contents write access. The workflow checks the tag against APK metadata, signs and verifies the release APK, then attaches it and a SHA-256 checksum to a GitHub Release. Signing secrets are only exposed to the tag signing step. No radio API credentials are needed.
