# Contributing to Orbit Launcher

Welcome! Orbit uses pure Android Views (no Compose dependency bloat), 120Hz `SpringAnimation` physics, and zero-battery lifecycle gating. Keeping builds fast and both distribution editions (`full` and `play`) clean requires following a few conventions below.

---

## 1. Environment Setup
- **JDK**: Java 17 (e.g., `JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home`)
- **Android SDK**: `compileSdk = 35`, `targetSdk = 35`, `minSdk = 33`
- **No extra dependencies**: Avoid adding heavy third-party libraries or background scheduling SDKs unless discussed.

## 2. Build & Test Commands
Always verify **both** editions before opening a PR:

```bash
# Play Edition (tests + APK + stripped manifest check)
JAVA_HOME=/opt/homebrew/opt/openjdk@17 ./gradlew testDebugUnitTest assembleDebug -PorbitEdition=play --console=plain

# Full / Sideload Edition (tests + APK)
JAVA_HOME=/opt/homebrew/opt/openjdk@17 ./gradlew testDebugUnitTest assembleDebug --console=plain
```

Check `app/build/intermediates/merged_manifests/debug/processDebugManifest/AndroidManifest.xml` whenever modifying permissions, services, or receivers.

---

## 3. UI & Design System Conventions
- **Use shared tokens & helpers** in [`OrbitUiKit.kt`](app/src/main/java/com/orbit/launcher/ui/OrbitUiKit.kt) and [`OrbitUi.kt`](app/src/main/java/com/orbit/launcher/core/OrbitUi.kt):
  - `OrbitSpacing` (8dp grid), `OrbitRadii`, and `dp()` extensions on `Context` and `View`.
  - Use Android's `OrbitPalette` Material You tokens (`primary`, `primaryContainer`, `surface`, `surfaceContainerHigh`, `surfaceContainerHighest`, `errorContainer`).
  - Maintain **48dp minimum touch targets** on all interactive controls, icon badges, and action rows (`minHeight = dp(48)`).
  - Never request a sensitive permission without showing a plain-English `PermissionDisclosureSheet` explaining *what it enables*, *on-device privacy*, and *fallback behavior*.
- **Domain naming**: Name classes, helpers, and tests after *what they do* (e.g., `ContextualPlaceAndRadarTest`), never chronological labels (`Wave*`, `Phase*`).
- **Focused modules**: Keep coordinators and view delegates small and single-purpose (~300–600 lines) rather than growing `LauncherActivity` or `SettingsActivity`.

---

## 4. Adding a New Setting
1. Add the field to `OrbitPrefs` in [`LauncherModels.kt`](app/src/main/java/com/orbit/launcher/core/LauncherModels.kt) with a safe default value (so legacy `.orbit.json` backups continue decoding cleanly).
2. Register a `SettingsSearchItem` in [`SettingsRegistry.kt`](app/src/main/java/com/orbit/launcher/settings/SettingsRegistry.kt) with clear title, subtitle, search keywords, category, and `SettingCapability` (if gated).
3. Render the control using `SettingsComponents` in [`SettingsActivity.kt`](app/src/main/java/com/orbit/launcher/SettingsActivity.kt) with matching `itemId = "<your_id>"` so Search tap-to-scroll and highlight pulse work automatically.
4. Keep user-facing copy free of internal jargon and run `ArchitectureGuardrailTest`.

---

## 5. Gating a Sideload-Only Feature (`full` vs. `play`)
If a feature requires Accessibility, `READ_MEDIA_IMAGES` / `MANAGE_MEDIA`, or a `specialUse` Foreground Service:
1. Declare permissions/components in `app/src/main/AndroidManifest.xml`.
2. Add a `tools:node="remove"` entry in [`app/src/play/AndroidManifest.xml`](app/src/play/AndroidManifest.xml) so Play builds strip it statically.
3. Guard entry points, background observers, and Settings items via [`OrbitCapabilities`](app/src/main/java/com/orbit/launcher/core/OrbitCapabilities.kt) and `SettingCapability`.
4. Never reference or link external sideloaded APKs anywhere inside Play UI strings.
5. Add unit test coverage using `OrbitCapabilities.overrideForTests(...)` inside a `try/finally { OrbitCapabilities.resetForTests() }` block.

---

## 6. PR Checklist
- [ ] Play Edition compiles with **0 Kotlin warnings**, passes all JVM tests, and excludes restricted manifest entries.
- [ ] Default Full Edition compiles with **0 Kotlin warnings** and passes all JVM tests.
- [ ] No `@SerialName` keys or existing `.orbit.json` fields broken.
- [ ] No background polling, `ACCESS_BACKGROUND_LOCATION`, or non-interactive wakeups introduced.
