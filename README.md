# DS Mobile

A mobile companion for [DeepSeek Harness (dsh)](https://github.com/deepseek-ai/deepseek-harness) and [DS Bot](https://github.com/Fei-Craft/DS-Bot), with native iOS and Android apps and a self-hosted relay.

## iOS Screenshots

| Home Screen Icon | DS Bot Team List | Real-time Chat |
| :---: | :---: | :---: |
| <img src="docs/screenshots/home.png" width="240" alt="DS Mobile Home Screen Icon" /> | <img src="docs/screenshots/list.png" width="240" alt="DS Bot Team List" /> | <img src="docs/screenshots/chat.png" width="240" alt="Real-time Chat" /> |

## Why DS Mobile?

- **Zero-trust & self-hosted**: Run the lightweight WebSocket relay on your own Mac (`127.0.0.1:8787`) behind your own Cloudflare Tunnel or reverse proxy. Traffic is end-to-end encrypted with `Noise_IK_25519_ChaChaPoly_SHA256`, while the relay forwards ciphertext blindly and restricts host registration to direct loopback by default.
- **Complete mobile companion**: Pair via QR code, follow live streaming replies in 1-on-1 and group chats, send photos, videos, and files alongside text messages, and handle approval requests on the go—with 23 animated DS Bot vector characters, unread indicators, and local notifications.
- **Fast & resilient**: Instant startup from local disk cache, incremental sync (`revision` + `liveKey`), on-demand history pagination, and automatic reconnection with LAN fast-path probing (prefers a reachable local relay before falling back to the remote endpoint).
- **Native iOS (17+)**: 100% SwiftUI + Apple `CryptoKit` with zero third-party Swift dependencies, Keychain device keys (`WhenUnlockedThisDeviceOnly`), and `BGAppRefreshTask` background refresh.
- **Native Android (8.0+ / API 26+)**: Jetpack Compose + Material 3, Bouncy Castle cryptography, Android Keystore-backed `EncryptedSharedPreferences`, a foreground service for background reply and approval notifications with `WorkManager` as a fallback, and CameraX + ZXing QR scanning without requiring Google Play Services.

---

## Architecture

```text
DS Mobile (iOS / Android) ── WebSocket ── Cloudflare Tunnel / Proxy
                                                  │
                                                  ▼
                                      Local Relay (127.0.0.1:8787)
                                                  │
                                                  ▼
                                            DS Bot HostLink

Noise_IK encrypts application traffic end to end between DS Mobile and HostLink.
```

---

## Quick Start

### 1. Start the Local Relay

Requires **Node.js 20+** (Node 24 recommended):

```bash
cd relay
pnpm install # or npm install
PORT=8787 DSBOT_LINK_DATA=~/.dsh/bot/relay-devices.json npm start
```

Verify health:
```bash
curl http://127.0.0.1:8787/healthz
```

### 2. Expose via Cloudflare Tunnel (Fixed Domain)

Add an ingress rule to `~/.cloudflared/config.yml`:

```yaml
ingress:
  - hostname: ds.yourdomain.com
    service: http://localhost:8787
  - service: http_status:404
```

Bind DNS and run `cloudflared`:
```bash
cloudflared tunnel route dns <YOUR_TUNNEL_ID> ds.yourdomain.com
cloudflared tunnel run <YOUR_TUNNEL_ID>
```

### 3. Configure DeepSeek Harness (`ds-bot`)

1. Open **DeepSeek Harness → Settings → Connect → Phone**.
2. Set **Server** to your local loopback relay:
   ```text
   ws://127.0.0.1:8787/v1/link
   ```
3. Enable **Phone access** and generate a pairing QR code (**Phone App** QR code).

### 4. Build & Install the iOS App

Requires **Xcode 16+** and [XcodeGen](https://github.com/yonaskolb/XcodeGen) (`brew install xcodegen`):

```bash
cd ios
xcodegen generate
open DSMobile.xcodeproj
```

In Xcode:
1. Select your Apple Developer Team & a unique Bundle Identifier under **Signing & Capabilities**.
2. Build & run onto your iPhone (`⌘R`).
3. Open **DS Mobile**, enter your public Relay URL (`wss://ds.yourdomain.com/v1/link`) in the optional override field, and scan the **Phone App** QR code from DeepSeek Harness.

### Run the iOS App on Mac

Download the Mac Catalyst DMG alongside the Android APK from [GitHub Releases](https://github.com/huhuanming/ds-mobile/releases). The DMG contains a universal app for Apple Silicon and Intel Macs. It uses ad hoc signing, so macOS may block the first launch. [Apple's guide to opening apps on Mac](https://support.apple.com/en-us/102445) explains the first-launch prompt.

Generate the Xcode project as above, open it, and select the **My Mac (Mac Catalyst)** destination. For a quick launch check with ad hoc signing, run these commands from `ios/`:

```sh
xcodebuild -project DSMobile.xcodeproj -scheme DSMobile -configuration Release \
  -destination 'platform=macOS,variant=Mac Catalyst' -derivedDataPath DerivedData/mac-catalyst \
  CODE_SIGN_IDENTITY=- CODE_SIGNING_REQUIRED=NO build
open DerivedData/mac-catalyst/Build/Products/Release-maccatalyst/DSMobile.app
```

Pair the Mac app through the DS Bot pairing link or QR code, just as on iOS. Starting with v1.0.7, the ad hoc build uses the Secure Enclave to encrypt Relay credentials on supported Macs and reconnects after relaunch. On Macs without a Secure Enclave, a provisioning profile with Keychain Sharing is required to retain pairing after quitting. For a signed development build, select your Apple Developer team and bundle ID under **Signing & Capabilities**, add **Keychain Sharing** for the Mac Catalyst destination, and use the matching Mac Catalyst App Development profile.

### 5. Build & Install the Android App

The [Android APK workflow](https://github.com/huhuanming/ds-mobile/actions/workflows/android-apk.yml) builds a signed release APK on `main` and debug APKs for pull requests. Open a successful `main` run to download `ds-mobile-android-release` from **Artifacts**. Downloads are available for 7 days.

For a published APK, open [GitHub Releases](https://github.com/huhuanming/ds-mobile/releases). In the Android app, use **连接 → 检查更新** to check the latest release and open its APK download. The same button is available on the pairing screen.

Starting with Android 1.0.2, release builds use a consistent signing certificate. Installing over a previous release build preserves the pairing and local data. Moving from the v1.0.0 or v1.0.1 debug APK to the first signed release requires a one-time reinstall and pairing.

To publish a new version, raise `versionName` and `versionCode` in `android/app/build.gradle.kts`, push the commit to `main`, then push the matching tag. GitHub Actions builds both packages from the tagged commit, signs the Android APK with the release key, and publishes the APK and Mac DMG together as the Latest GitHub Release. A regular build on `main` still produces a downloadable Android artifact.

Requires **JDK 17+** and **Android SDK (API 35)**:

```bash
cd android
./gradlew testDebugUnitTest assembleDebug
```

Install the built APK (`android/app/build/outputs/apk/debug/app-debug.apk`) onto your Android phone via `adb install` or open `android/` in Android Studio.

---

## Tests

Verify Relay security hardening and byte-for-byte Swift `CryptoKit` ↔ Node.js `ds-bot` `Noise_IK` interoperability:

```bash
cd relay
node --test test/relay.test.mjs test/swift-noise-interop.test.mjs
```

---

## Credits & License

- Protocol compatibility and vector character assets derived from [Fei-Craft/DS-Bot](https://github.com/Fei-Craft/DS-Bot) (Apache-2.0).
- Licensed under the [Apache License 2.0](LICENSE).
