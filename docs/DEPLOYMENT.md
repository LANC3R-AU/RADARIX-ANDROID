# Deployment and verification

## Candidate gate

Version 1.0.0-rc1 uses version code 100. Keep the application ID com.radarix.app. Change versionName to 1.0.0 and increment versionCode only after these checks pass. Never reuse an uploaded version code.

1. Run the commands in README on the exact commit. Confirm release lint, R8, both JVM suites, dependency scan, APK and bundle packaging. Inspect the generated Room schema and commit migration changes with tests.
2. Verify the Android 8 and Android 15 device jobs. Inspect their uploaded reports. Run a physical phone and tablet pass with the same signing identity used for the upgrade. Verify that an existing v0.2 stream, favourite, history and region survive migration and plaintext preferences are gone.
3. Use a direct stream you are permitted to test. Confirm real audio, switch between compatible MP3, AAC and HLS feeds, pause via Bluetooth, disconnect the headset, interrupt with a call, lock the screen, dismiss the activity and stop via the notification or player. Verify sleep and reconnect cancellation. Interrupt connectivity, restore it within the retry budget and confirm recovery. Check expired URLs, HTTP errors and invalid media. Verify no HTTPS downgrade or local playlist file reads.
4. Check the three themes, rotation, 200% font scaling, TalkBack labels and order, contrast, minimum touch targets and keyboard navigation. Deny approximate location, test manual city sorting, grant once, then revoke. Check exports, import rejection and local deletion. Confirm no location is retained. Test widget and tile after process death.
5. Use the Desktop Head Unit and a supported car host to verify saved direct streams, metadata, play/pause and audio focus. Complete Android Auto media app quality and distribution review before claiming support. Disable car discovery for a distribution that cannot meet review requirements.
6. Check LeakCanary on debug after repeated rotations, switching streams and leaving the app. Review cold-start time with adb shell am start -W, and compare dumpsys batterystats before and after idle and active playback on the same device. Confirm no lingering playback wake lock after stopping. Profile release builds separately. Record device, build SHA, measurements and sign-off.
7. Reverify provider terms and links, attribution, accessibility, the privacy contact and store disclosures. Check the current target API and 16 KB page-size requirements before Play submission. No Play submission is automated.

## Protected distribution

Use the original release signing identity for upgrades. If none exists, the publisher should generate a dedicated Android signing key offline with Android Studio, store an encrypted backup separately and agree on key ownership before shipping. An upload key for Play App Signing can differ from the key used by Google to sign installed APKs. Plan distribution channels accordingly.

In GitHub Settings → Secrets and variables → Actions, configure these repository secrets from a trusted workstation. Never commit a keystore, put it in a PR, or post its contents in a log.

| Name | Contents |
| --- | --- |
| ANDROID_KEYSTORE_BASE64 | Base64 of the binary keystore without line wrapping |
| ANDROID_STORE_PASSWORD | Keystore password |
| ANDROID_KEY_ALIAS | Alias of the signing entry |
| ANDROID_KEY_PASSWORD | Private key password |

Restrict tag creation and workflow changes to trusted maintainers. Review the release workflow and action revisions before enabling signing. Provide contents write permission to the release job. On an approved commit create a matching tag, for example v1.0.0-rc1 for a prerelease. Pushing a tag publishes to GitHub after build, dependency and device checks pass. Never push a tag just to run tests.

The signing job receives the unsigned APK and bundle from the build job. It uses apksigner and jarsigner, verifies signatures, publishes APK, AAB and SHA256SUMS with generated notes and retains the R8 mapping as a workflow artifact. Download the mapping before expiry and archive it securely with the build SHA and signing certificate fingerprint. Artifacts inherit repository access. Treat the mapping as accessible to repository readers.

Download both assets and SHA256SUMS. Run sha256sum -c SHA256SUMS, apksigner verify --print-certs on the APK and jarsigner -verify on the AAB. Compare the certificate with the trusted release certificate. Install the APK on a clean device and over the prior release. Test an AAB-derived install with bundletool before any separate store review. If a bad release ships, withdraw it, fix forward with a higher version code and preserve signing identity.
