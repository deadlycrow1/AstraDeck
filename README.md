# AstraDeck 7.3.1 — AYN Thor

AstraDeck is an Android dashboard companion designed around the AYN Thor's dual-screen hardware.

## Included features

- **Nova Brainstorm Lab:** offline, template-based idea generation, variations, starter plans, and a saved idea vault.
- **On-device storage:** Brainstorm ideas are stored locally and included in AstraDeck profile JSON export/import.
- **Galaxy presentation:** animated starfield, nebula gradients, and cyan/violet/pink cosmic accents.
- **Free source package:** this project contains no subscription SDK, in-app purchase flow, or account requirement.

Brainstorm Lab is an offline tool; it is not presented as a connected generative-AI service.

## Build an APK with GitHub Actions

The workflow builds a debug APK on pushes to `main` or `master`, pull requests targeting those branches, or when manually started from the Actions tab. It installs only the Android SDK packages this project needs and does not request the obsolete `tools` package.

1. Upload the **contents** of this `AstraDeck-fixed` folder to the root of your GitHub repository. Do not upload the enclosing folder as an extra directory.
2. Make sure `.github/workflows/blank.yml` is included. Remove or disable any older AstraDeck build workflow so two builds do not run at once.
3. Commit the changes to `main` (or `master`).
4. Open **Actions** and select **Build AstraDeck v7.3.1 APK**.
5. When the run succeeds, download the artifact named `AstraDeck-AYN-Thor-debug-v7.3.1`.
6. Extract the downloaded artifact ZIP. The APK inside is `app-debug.apk`.

The workflow produces a debug APK for testing. It is not a signed release build. The debug application ID is `com.astradeck.thor.debug`.

## Local build

Requires JDK 17, Android SDK platform 35, Android build-tools 35.0.0, and Gradle 8.10.2.

```bash
gradle :app:assembleDebug
```

## Permissions and setup

Some optional functions require Android system permissions. Usage access, overlay access, notification access, and selected-file access must be granted by the device owner in Android settings or through Android's file picker. The app cannot grant these permissions silently.

No signing keys are included. A signed release build requires a private signing key managed securely outside the source repository.
