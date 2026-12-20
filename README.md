# MaruPlay

YouTube client for Android: background play, PiP, AMOLED black theme, SponsorBlock, no ads.
Home = the videos you watch the most (ranked by watch count and watch time, follows your usage).

## Architecture

- **Rust core** (`rust/`): YouTube search and stream resolution ([Oxipipe](https://github.com/oxistream/oxipipe), a maintained fork of [RustyPipe](https://codeberg.org/ThetaDev/rustypipe)),
  stream selection (codec / resolution / original audio track), SponsorBlock fetch + skip logic,
  watch history and the most-watched ranking. Exposed through JNI (`com.maru.play.Core`).
- **Kotlin / Compose** (`app/`): UI, Media3 player, MediaSession (background play, PiP) — the parts that
  have to talk to Android itself.

Stack (Dec 2026): AGP 9.5.1 · Gradle 9.9.0 · Kotlin 2.4.21 · compileSdk 37 / targetSdk 36 ·
Compose BOM 2026.09.00 · Media3 1.11.1 · Coil 3 · Rust (jni 0.21, rustypipe 0.11, reqwest/rustls)

Build: push to `main` → GitHub Actions builds the Rust core with cargo-ndk (arm64), then the
R8-shrunk APK (Artifacts → MaruPlay-apk).

License: RustyPipe is GPL-3.0, so MaruPlay must be distributed under GPL-3.0 as well.
