# LullPilot

A native Android controller for Happiest Baby **SNOO Smart Sleeper** bassinets, built with Kotlin and Jetpack Compose.

LullPilot brings the cloud authentication, device discovery, live telemetry, and remote control workflows of [`python-snoo`](https://github.com/Lash-L/python-snoo) into a fast, native Android app—without needing a terminal emulator or embedded Python runtime.

> **Disclaimer:** LullPilot is an independent, unofficial controller and is not affiliated with, endorsed by, or supported by Happiest Baby, Inc. Because it communicates with undocumented cloud endpoints, upstream changes by Happiest Baby may affect connectivity.

---

## Screenshots

<p align="center">
  <table>
    <tr>
      <td align="center">
        <img src="docs/screenshots/login_light.png" alt="LullPilot Login Screen (Light Mode)" width="270" />
        <br />
        <sub><b>Sign In — Light Mode</b></sub>
      </td>
      <td align="center">
        <img src="docs/screenshots/login_dark.png" alt="LullPilot Login Screen (Dark Mode)" width="270" />
        <br />
        <sub><b>Sign In — Dark Mode</b></sub>
      </td>
    </tr>
  </table>
</p>

---

## Features

- **One-Time Encrypted Sign-In** — Authenticates with your Happiest Baby SNOO cloud account and stores your credentials and tokens encrypted on-device using Android Keystore (AES-256-GCM) and Jetpack DataStore, with automatic token refresh.
- **Multi-Device Discovery & Switching** — Lists all SNOO bassinets paired to your account (displaying name and serial number), remembers your active device, and lets you switch bassinets from the top bar.
- **Live Bassinet Status** — Streams real-time status updates showing connection state, active soothing level, Hold lock status, safety clip state, and last-updated timestamp.
- **One-Tap Weaning Mode + Hold Toggle** — Sends `WEANING_BASELINE` with an interactive **Hold (Lock Level)** switch (defaulting to **ON**).
- **Basic Soothing Level Controls** — Quick controls for **Stop**, **Baseline**, and **Levels 1–4** that respect the Hold toggle and highlight the active state.
- **System-Adaptive Light & Dark Theme** — Automatically follows Android's Light and Dark mode settings with a warm Daylight Linen palette and a low-glare Midnight Nursery palette.

---

## Prerequisites

Before building locally, make sure you have:

- **Git**
- **JDK 17 or newer** (Gradle compiles Kotlin/Java bytecode targeting Java 11)
- **Android Studio** (recent version supporting Android Gradle Plugin `9.1.1` and Gradle `9.3.1`) or the standalone **Android SDK Command-Line Tools**
- **Android SDK Platform 37** (`compileSdk = 37`, `targetSdk = 37`, `minSdk = 24`)

No external API keys are required to build or run LullPilot—your SNOO account email and password are entered directly inside the app on first launch.

---

## Pulling & Building Locally

### 1. Clone the repository

```bash
git clone <your-github-repo-url>
cd <repo-folder>
```

### 2. Ensure a local `debug.keystore` exists

`app/build.gradle.kts` signs debug builds using a `debug.keystore` file in the repository root (`storePassword = "android"`, `keyAlias = "androiddebugkey"`, `keyPassword = "android"`). Because keystore files are excluded from Git, generate one locally once after cloning if it does not already exist:

```bash
keytool -genkey -v \
  -keystore debug.keystore \
  -storepass android \
  -alias androiddebugkey \
  -keypass android \
  -keyalg RSA \
  -keysize 2048 \
  -validity 10000 \
  -dname "CN=Android Debug,O=Android,C=US"
```

### 3. Build & run

#### Option A: Android Studio

1. Open the cloned repository folder in **Android Studio**.
2. Let Gradle sync and download dependencies (make sure Android SDK 37 is installed via **Settings → Languages & Frameworks → Android SDK**).
3. Select a connected Android device or emulator and click **Run (`app`)**.

#### Option B: Command Line (Gradle Wrapper)

Build a debug APK:

```bash
./gradlew assembleDebug
```

The APK is generated at:

```text
app/build/outputs/apk/debug/app-debug.apk
```

Install directly onto a connected Android device (with USB Debugging enabled) or running emulator:

```bash
./gradlew installDebug
```

Run the local JVM and Robolectric unit test suite:

```bash
./gradlew :app:testDebugUnitTest
```

### 4. Building a signed release locally (optional)

Release builds read upload keystore credentials from environment variables:

```bash
export KEYSTORE_PATH="/path/to/my-upload-key.jks"
export STORE_PASSWORD="your-store-password"
export KEY_PASSWORD="your-key-password"

./gradlew assembleRelease   # APK
./gradlew bundleRelease     # Android App Bundle (.aab)
```

### 5. Automated GitHub Releases (GitHub Actions)

This repository includes `.github/workflows/release.yml`, which automatically runs unit tests, builds the APK, and creates a GitHub Release with the compiled APK attached.

**Trigger a release in either of two ways:**
- **GitHub UI (no CLI needed):** Go to your repository's **Actions** tab → **Release Android APK** → **Run workflow**, enter a version tag such as `v1.0.0`, and click **Run workflow**.
- **Git tag push:**
  ```bash
  git tag v1.0.0
  git push origin v1.0.0
  ```

By default, the workflow builds an installable debug-signed APK (reusing `debug.keystore.base64` when present so updates install cleanly over existing builds). To publish a release-signed APK automatically instead, add three repository secrets under **Settings → Secrets and variables → Actions**:
- `SIGNING_KEYSTORE_BASE64` (base64-encoded `.jks` file with alias `upload`)
- `STORE_PASSWORD`
- `KEY_PASSWORD`

---

## Project Structure & Making Changes

LullPilot follows an MVVM + Repository architecture designed to make adding new SNOO settings straightforward:

```text
app/src/main/java/com/example/
├── MainActivity.kt                  # Edge-to-edge host and screen routing
├── ui/theme/                        # Adaptive Light/Dark Material 3 theme, colors, and bundled typography
└── snoo/
    ├── di/LullPilotContainer.kt     # Manual dependency wiring
    ├── model/SnooModels.kt          # SnooLevel, extensible SnooCommand, SnooDevice, SnooLiveStatus
    ├── storage/SecureCredentialStore.kt # Android Keystore AES-256-GCM + DataStore persistence
    ├── remote/
    │   ├── SnooCloudApi.kt          # Cognito + Happiest Baby REST auth, device list, realtime auth
    │   ├── SnooRealtimeClient.kt    # Real-time telemetry subscription and command publisher
    │   ├── SnooTelemetryParser.kt   # Command JSON serialization & ActivityState payload parsing
    │   └── SnooExceptions.kt        # Typed auth/network/command errors
    ├── data/SnooRepository.kt       # Coordinates storage, auto token refresh, and cloud clients
    └── ui/
        ├── SnooViewModel.kt         # StateFlow UI state & command dispatch
        ├── SignInScreen.kt          # First-run & credential update screen
        ├── DashboardScreen.kt       # Adaptive phone/tablet dashboard & top bar
        ├── DashboardComponents.kt   # LiveStatusHeroCard, WeaningModeCard, BasicLevelsCard
        └── DashboardSheets.kt       # Device picker, account settings sheet, sign-out dialog
```

### Adding New SNOO Settings Later

To add another SNOO command (for example, volume, motion limiter, or car ride mode):

1. **Model**: Add a new variant to the sealed `SnooCommand` interface in `snoo/model/SnooModels.kt`.
2. **Wire Format**: Serialize the command payload in `SnooTelemetryParser.serializeCommand(...)` and parse any new telemetry fields in `SnooTelemetryParser.parseActivityPayload(...)`.
3. **State & Action**: Expose an action method in `snoo/ui/SnooViewModel.kt` that calls `repository.sendCommand(...)`.
4. **UI Control**: Add a Material 3 control card or toggle in `DashboardComponents.kt` and wire it into `DashboardScreen.kt`.
5. **Tests**: Add unit coverage in `app/src/test/java/com/example/SnooProtocolAndViewModelTest.kt` and verify with `./gradlew :app:testDebugUnitTest`.

---

## Security & Privacy

- **Hardware-Backed Encryption**: SNOO account credentials and tokens are encrypted with an Android Keystore AES-256-GCM key before being written to local DataStore preferences.
- **No Cloud Backup of Secrets**: `android:allowBackup="false"` and `android:usesCleartextTraffic="false"` are enforced in `AndroidManifest.xml`.
- **Strict HTTPS Allowlist**: Outbound traffic is restricted over HTTPS exclusively to AWS Cognito, Happiest Baby, and PubNub hosts, and device serial numbers are validated before constructing channel paths.
- **Clean Sign-Out**: Signing out immediately cancels live telemetry streams and wipes all locally saved credentials and device preferences.
