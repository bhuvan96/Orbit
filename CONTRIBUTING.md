# Contributing to Orbit Launcher

Welcome! Orbit uses pure Android Views (no Compose dependency bloat), 120Hz `SpringAnimation` physics, and zero-battery lifecycle gating as a single free, sideload-only APK.

---

## 1. Environment Setup
- **JDK**: Java 17
- **Android SDK**: `compileSdk = 35`, `targetSdk = 35`, `minSdk = 33`
- **No extra dependencies**: Avoid adding heavy third-party libraries, billing SDKs, or background scheduling SDKs unless discussed.

## 2. Build & Test Commands
Verify unit tests, lint, and R8 release packaging before opening a PR:

```bash
# Run JVM & Robolectric unit tests + assemble debug APK
./gradlew testDebugUnitTest assembleDebug --console=plain

# Run Android lint checks
./gradlew lintDebug --console=plain

# Build R8-shrunk release APK
./gradlew assembleRelease --console=plain
```

Check `app/build/intermediates/merged_manifests/release/processReleaseManifest/AndroidManifest.xml` whenever modifying permissions, services, or receivers.

---

## 3. UI & Design System Conventions
- **Use shared tokens & helpers** in `com.orbit.launcher.ui`:
  - `OrbitSpacing` (8dp grid), `OrbitRadii`, and `dp()` / `dpF()` extensions on `Context` and `View`.
  - Use Android's `OrbitPalette` Material You tokens (`primary`, `primaryContainer`, `surface`, `surfaceContainerHigh`, `surfaceContainerHighest`, `errorContainer`).
  - Maintain **48dp minimum touch targets** on all interactive controls, icon badges, and action rows (`minHeight = dp(48)`).
  - Never request a sensitive permission without showing a plain-English `PermissionDisclosureSheet` explaining *what it enables*, *on-device privacy*, and *fallback behavior*.
- **Domain naming**: Name classes, helpers, and tests after *what they do* (e.g., `ContextualPlaceAndRadarTest`), never chronological labels (`Wave*`, `Phase*`).
- **Focused modules**: Keep coordinators, sections, and view delegates small and single-purpose (~300–600 lines) rather than growing `LauncherActivity` or `SettingsActivity`.

---

## 4. Adding a New Setting
1. Add the field to `OrbitPrefs` in [`LauncherModels.kt`](app/src/main/java/com/orbit/launcher/core/LauncherModels.kt) with a safe default value (so legacy `.orbit.json` backups continue decoding cleanly).
2. Register a `SettingsSearchItem` in [`SettingsRegistry.kt`](app/src/main/java/com/orbit/launcher/settings/SettingsRegistry.kt) with clear title, subtitle, search keywords, category, and tier (`BASIC` / `ADVANCED`).
3. Render the control inside the matching section under `settings/sections/` with matching `itemId = "<your_id>"` so Search tap-to-scroll and highlight pulse work automatically.
4. Extract all user-visible strings into `app/src/main/res/values/strings*.xml`, keep user copy free of internal jargon and Pixel-exclusive wording, and run `ArchitectureGuardrailTest`.

---

## 5. PR Checklist
- [ ] Compiles cleanly with `testDebugUnitTest`, `lintDebug`, and `assembleRelease` passing.
- [ ] No `@SerialName` keys or existing `.orbit.json` fields broken.
- [ ] No `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, `ACCESS_BACKGROUND_LOCATION`, `com.android.vending.BILLING`, `WorkManager`, or background polling introduced.
