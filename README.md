# Jellite Android (`com.mobulum.jellite`)

Ultra-fast native Kotlin + Jetpack Compose + **Media3 (`MediaLibraryService`)** music client for **Jellite** and **Jellyfin**, built for huge 6,000+ track playlists, **Android Auto**, and **native Cloudflare mTLS**.

## Key Features

- **Native Cloudflare mTLS**: Import `.p12`/`.pfx` client certificates (encrypted at rest via Android Keystore AES-256-GCM) or select a system **Android KeyChain** certificate per server. Works seamlessly in background playback, smart caching, and **Android Auto artwork (`OkHttpBitmapLoader`)**.
- **Built for Massive Playlists**: Paged `StartIndex`/`Limit` sync into **Room + FTS4** (instant local offline search guaranteed on all Android versions).
- **Smart Lookahead Cache**: Media3 `SimpleCache` pre-buffers the next *N* tracks in queue (with optional Wi-Fi-only toggle) and supports 1-tap offline playlist pinning.
- **Android Auto (`MediaLibraryService`)**: Full browse tree (`Playlists`, `Recently Played`, `Offline Cache`), voice/text FTS4 search, playback resumption, and mTLS cover art.

## Build & Test

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew testDebugUnitTest assembleDebug
```
