# PulseQueue

A single-activity Jetpack Compose Android application that automates personal Instagram follow/unfollow workflows using task queues fetched from the `pr.social` REST API (`GET /services?api_token=...`).

## Build Instructions

```bash
# Debug APK
./gradlew assembleDebug

# Release APK
./gradlew assembleRelease

# Unit & Robolectric tests
./gradlew :app:testDebugUnitTest
```

## Signing Instructions

Release builds use the `release` signing configuration in `app/build.gradle.kts`, which reads:

- `KEYSTORE_PATH` (defaults to `my-upload-key.jks` at the project root)
- `STORE_PASSWORD`
- `KEY_PASSWORD`
- Key alias: `upload`

Generate an upload keystore if needed:

```bash
keytool -genkey -v -keystore my-upload-key.jks -keyalg RSA -keysize 2048 -validity 10000 -alias upload
```

Export `KEYSTORE_PATH`, `STORE_PASSWORD`, and `KEY_PASSWORD` in your environment before running `./gradlew assembleRelease`.

## Setup Inputs

1. **Instagram Cookie Header**: Paste your authenticated Instagram web cookie header containing at least `sessionid`, `csrftoken`, `ds_user_id`, and `mid`, then tap **Verify** to resolve `@username` and your current `following_count`.
2. **pr.social API Token & Base URL**: Confirm the base URL (default `https://api.pr.social/api/v1`) and enter your `api_token`, then tap **Test** to validate connectivity and latency.
3. **Thresholds & Delays**: Adjust the follow threshold (default `80`) and randomized follow/unfollow delay windows, then tap **Save & Continue**.

## Using the `⚙ API` Floating Action Button

The **`⚙ API`** FAB stays pinned on **every screen** (Setup, Dashboard, Logs, and the in-app Instagram Browser). Tapping it opens the **pr.social API config** modal bottom sheet where you can edit the base URL or `api_token`, run an inline **Test connection** check, and **Save**. The automation engine observes `ConfigRepository` via `StateFlow` on every loop iteration and cancels/retries any in-flight `/services` request immediately when the token or base URL changes — no service restart required.

## Rate Limits & Safe Defaults

Instagram enforces strict, dynamic velocity checks (`feedback_required`, `rate_limited`, and `checkpoint_required`) on automated friendship mutations. Defaults in PulseQueue — **30s–90s** randomized follow delays, **20s–60s** unfollow delays, **20 follows/hour**, **100 follows/day**, and an **80-account** self-followed cycle threshold — are chosen well under observed soft-throttle boundaries, backed by exponential backoff (`15m → 30m → 60m → 120m`) and automatic stop-and-notify protection on consecutive throttles.
