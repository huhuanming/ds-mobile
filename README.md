# DS Mobile

A mobile companion for [DeepSeek Harness (dsh)](https://github.com/deepseek-ai/deepseek-harness) and [DS Bot](https://github.com/Fei-Craft/DS-Bot), with native iOS and Android apps and a self-hosted relay.

## iOS Screenshots

| Home Screen Icon | DS Bot Team List | Real-time Chat |
| :---: | :---: | :---: |
| <img src="docs/screenshots/home.png" width="240" alt="DS Mobile Home Screen Icon" /> | <img src="docs/screenshots/list.png" width="240" alt="DS Bot Team List" /> | <img src="docs/screenshots/chat.png" width="240" alt="Real-time Chat" /> |

## Why DS Mobile?

### Shared on iOS & Android

- **Zero-trust, self-hosted architecture**: Run the lightweight WebSocket relay on your own Mac (`127.0.0.1:8787`) and expose it via your own Cloudflare Tunnel or reverse proxy. Traffic between the phone and DS Bot host is end-to-end encrypted with `Noise_IK_25519_ChaChaPoly_SHA256`; the relay forwards ciphertext blindly and restricts host registration to direct loopback by default.
- **Full DS Bot companion**: Pair via QR code, follow live streaming replies in 1-on-1 and group chats, and handle approval requests on the go—complete with 23 animated DS Bot vector characters, unread indicators, and local notifications.
- **Fast startup & resilient sync**: Instant cold start from local disk cache, incremental sync (`revision` + `liveKey`), on-demand history pagination, and automatic reconnection.

### Platform specifics

- **iOS 17+**: 100% native SwiftUI and Apple `CryptoKit` with zero third-party Swift dependencies, Keychain-stored device keys (`WhenUnlockedThisDeviceOnly`), `BGAppRefreshTask` background refresh, and LAN fast-path probing (prefers a reachable local relay before falling back to the remote endpoint).
- **Android 8.0+ (API 26+)**: Native Jetpack Compose & Material 3, Bouncy Castle cryptography, Android Keystore-backed `EncryptedSharedPreferences`, `WorkManager` background sync, and CameraX + ZXing QR scanning without requiring Google Play Services.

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

### 5. Build & Install the Android App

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
