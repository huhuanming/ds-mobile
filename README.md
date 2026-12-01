# DS Mobile

Zero-trust, self-hosted **local Relay** + **native SwiftUI iOS** & **Jetpack Compose Android** clients for [DeepSeek Harness (dsh)](https://github.com/deepseek-ai/deepseek-harness) and [DS Bot](https://github.com/Fei-Craft/DS-Bot).

## Screenshots

| Home Screen Icon | DS Bot Team List | Real-time Chat |
| :---: | :---: | :---: |
| <img src="docs/screenshots/home.png" width="240" alt="DS Mobile Home Screen Icon" /> | <img src="docs/screenshots/list.png" width="240" alt="DS Bot Team List" /> | <img src="docs/screenshots/chat.png" width="240" alt="Real-time Chat" /> |

## Why DS Mobile?

- **Zero third-party cloud**: Run the lightweight WebSocket Relay directly on your own Mac (`127.0.0.1:8787`) and expose it through your own Cloudflare Tunnel (or reverse proxy).
- **Zero-trust against relay/tunnel compromise**:
  - End-to-end encrypted with **`Noise_IK_25519_ChaChaPoly_SHA256`** using Apple native `CryptoKit` — keys stay in iOS Keychain (`WhenUnlockedThisDeviceOnly`).
  - The Relay is a blind ciphertext forwarder and **strictly restricts `role="host"` registration to direct local loopback** (rejecting requests carrying `CF-Connecting-IP`, `CF-Ray`, or `X-Forwarded-For` headers).
  - Even if your tunnel or relay is compromised, attackers cannot decrypt traffic, forge phone commands, or hijack your host.
- **Native iOS experience**:
  - 100% native SwiftUI (iOS 17+), zero third-party Swift dependencies.
  - Animated official DS Bot vector character pack (23 characters with eye gaze, blinking, breathing, working bounce, and 2×2 group chat avatars).
  - Local disk cache (0ms cold start) + `ds-bot` native incremental sync (`revision` + `liveKey`) + paginated chat loading.
  - Auto-reconnect (LAN fast-path + Cloudflare Tunnel fallback, exponential backoff, foreground resume, 20s heartbeat), unread blue dots, local notifications, and iOS `BGAppRefreshTask` silent background polling.
- **Native Android experience**:
  - 100% native Jetpack Compose & Material 3 (Android 8.0+ / API 26+), with full feature parity alongside iOS.
  - End-to-end `Noise_IK_25519_ChaChaPoly_SHA256` encryption (`BouncyCastle`) with keys stored in Android Keystore-backed `EncryptedSharedPreferences`.
  - Built-in CameraX + ZXing QR pairing, the same 23 animated DS Bot vector characters (Canvas-rendered), local disk cache, and real-time `OkHttp` WebSocket streaming.
  - Auto-reconnect, unread indicators, system notifications, and `WorkManager` background sync.

---

## Architecture

```text
┌───────────────────┐     wss://ds.yourdomain.com/v1/link     ┌───────────────────────────────┐
│   iOS (DS Mobile) │ ──────────────────────────────────────▶ │ Cloudflare Tunnel / Proxy     │
│  SwiftUI + Noise  │ ◀═════════════════════════════════════▶ │   └──▶ Local Relay (127.0.0.1)│
│  Keychain (X25519)│     End-to-End Noise_IK Ciphertext      │         └──▶ ds-bot HostLink  │
└───────────────────┘                                         └───────────────────────────────┘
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
