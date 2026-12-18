# RedDl

RedDl is an Android Reddit media downloader.

## Features in progress
- Download Reddit images, GIFs, and videos
- Preserve video audio when available
- Built-in download gallery and history
- Clipboard URL detection
- Share downloaded media
- Download progress and error handling

## Technology
- Kotlin
- Jetpack Compose and Material 3
- WorkManager
- Retrofit and OkHttp
- Android Media3

## Minimum Android version
Android 8.0 (API 26)

## Build
Push to `main` or manually run the **Build RedDl APK** workflow in GitHub Actions. The workflow always uploads a debug APK.

## Optional release APK signing

The workflow also builds and uploads a signed release APK when all four GitHub Actions repository secrets are configured:

- `RELEASE_KEYSTORE_BASE64`: the release keystore file encoded as Base64
- `RELEASE_KEYSTORE_PASSWORD`: the keystore password
- `RELEASE_KEY_ALIAS`: the key alias
- `RELEASE_KEY_PASSWORD`: the key password

Create and securely back up your own release keystore. Never commit the keystore or its passwords to this repository. Losing the keystore can prevent you from publishing updates that install over an existing release.

If the signing secrets are not configured, the debug APK still builds normally; the signed release build is skipped.
