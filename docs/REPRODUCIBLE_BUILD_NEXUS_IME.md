# OSIRIS NEXUS IME — Reproducible Build & Verification Guide (`v2.0.0-nexus`)

## 1. Pinned Build Environment (Node Beta Reference)

| Component | Pinned Version / Digest |
| :--- | :--- |
| **Java Toolchain (`JAVA_HOME`)** | Eclipse Temurin OpenJDK `17.0.21.1+2` (`x86_64` Linux, archive SHA-256 `0b0ac5eab6db6abaec68c9913bcddb31321e5da411c45073d520d9c125e6f7b4`) |
| **Gradle Wrapper** | `9.1.0` (`gradle-wrapper.properties` SHA-256 `a17ddd85a26b6a7f5ddb71ff8b05fc5104c0202c6e64782429790c933686c806`) |
| **Android Gradle Plugin (AGP)** | `9.0.1` |
| **Kotlin Compiler** | `2.3.20` (`jvmToolchain(17)`) |
| **Android Compile / Target SDK** | `compileSdk = 36`, `targetSdk = 36`, `minSdk = 33` (`Android SDK Build-Tools 36.0.0`) |

---

## 2. Offline-Ready Deterministic Build & Unit Verification

Run from the `osiris-android` repository root:

```bash
export JAVA_HOME="$HOME/.jdks/temurin-17"
export ANDROID_HOME="$HOME/Android/Sdk"
export PATH="$JAVA_HOME/bin:$PATH"

# 1. Execute all JVM unit, property-based, firewall, replay, and layout test suites
./gradlew test --no-daemon --console=plain

# 2. Assemble installable Debug APK, Instrumentation APK, and Unsigned Release APK
./gradlew assembleDebug assembleDebugAndroidTest assembleRelease --no-daemon --console=plain
```

### Build Outputs
- Debug APK: `app/build/outputs/apk/debug/app-debug.apk`
- Instrumentation APK: `app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk`
- Unsigned Release APK: `app/build/outputs/apk/release/app-release-unsigned.apk`

---

## 3. Physical Node Alpha (`SM-F971U1` Galaxy Z Fold8) Transactional Deployment & Instrumentation Acceptance

Using the Windows-bridged canonical `node_alpha` wrapper (`~/.local/bin/osiris-adb`):

```bash
# 1. Install / upgrade application and instrumentation packages
osiris-adb install -r app/build/outputs/apk/debug/app-debug.apk
osiris-adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk

# 2. Enable OSIRIS NEXUS IME in Android InputMethodManager (keeps user's active IME until selected)
osiris-adb shell ime enable org.osiris.android/.keyboard.ime.OsirisSmartKeyboardService

# Optional: Set OSIRIS NEXUS IME as the active input method on Node Alpha
# osiris-adb shell ime set org.osiris.android/.keyboard.ime.OsirisSmartKeyboardService

# 3. Execute on-device AndroidJUnit4 acceptance tests on physical Galaxy Z Fold8 hardware
osiris-adb shell am instrument -w -r \
  -e class com.example.osirisandroid.ime.NexusImePhysicalDeviceTest \
  org.osiris.android.test/androidx.test.runner.AndroidJUnitRunner
```

---

## 4. SBOM, SHA-256 Manifest & `osiris.sync.v1` Ledger Verification

All build artifacts, CycloneDX 1.5 SBOM (`sbom.cdx.json`), `SHA256SUMS.txt`, per-run device evidence, and RFC 8785 (`OSIRIS-CANONICAL-JSON-V1`) receipts are staged inside `$HOME/OSIRIS/`:

```bash
~/.venvs/osiris/bin/python ~/src/quantum-osiris/osiris-governance/scripts/alpha_beta_sync.py \
  verify-ledger ~/OSIRIS/manifests/nexus_ime_sync_ledger.jsonl
```

---

## 5. Rollback Instructions

- **Device Rollback (Switch back to Samsung Keyboard immediately):**
  ```bash
  osiris-adb shell ime set com.samsung.android.honeyboard/.service.HoneyBoardService
  ```
- **Repository Rollback (Discard `feat/osiris-nexus-ime` branch changes cleanly):**
  ```bash
  git checkout main
  git branch -D feat/osiris-nexus-ime
  ```
