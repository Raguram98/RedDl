# RedDl

RedDl is a native Android app for saving media from Reddit posts.

## Implemented in 0.2.0

- Resolve public Reddit post links using Reddit's JSON endpoint.
- Download direct Reddit-hosted images and GIF files.
- Download Reddit-hosted videos using the DASH manifest.
- Merge separate video and audio tracks into an MP4 when both streams are available.
- Save downloaded files under the phone's **Downloads/RedDl** folder on Android 10 and newer.
- Paste a Reddit link from the clipboard.

## Still in progress

- Multi-image gallery downloads and a persistent in-app download gallery.
- Download history, per-download progress, and background downloads.
- Share actions and automatic clipboard detection.
- More resilient handling for private, removed, rate-limited, and non-standard Reddit posts.

## Technology

- Kotlin, Jetpack Compose, and Material 3
- OkHttp and Kotlin coroutines
- Android MediaExtractor and MediaMuxer
- MediaStore for saving downloads

## Minimum Android version

Android 8.0 (API 26)

## Build

Push to `main` or manually run the **Build RedDl APK** workflow in GitHub Actions. The workflow uploads a debug APK and, when signing secrets are configured, a signed release APK.

## Optional release APK signing

The workflow uses these GitHub Actions repository secrets:

- `RELEASE_KEYSTORE_BASE64`
- `RELEASE_KEYSTORE_PASSWORD`
- `RELEASE_KEY_ALIAS`
- `RELEASE_KEY_PASSWORD`

Never commit the keystore or its passwords to this repository. Keep a secure backup of the release keystore; it is needed to sign future updates.
