# Foreground Location Milestone

Android 0.3.0 adds a local, opt-in location screen for an authenticated, enrolled, non-revoked device. It uses Android LocationManager, existing foreground coarse/fine permissions and the existing dependency set. No background service, WorkManager, background-location permission, map service, upload, remote sensor request or new backend endpoint is supplied.

## Controls and Lifetime

The location icon appears alongside device controls after enrollment. Start/Resume first shows an explicit collection-and-local-storage consent dialog. Permission must already be allowed; the shield opens the permission center. Approximate access requests only an available network provider; precise access can also use GPS. Provider availability and update cadence depend on Android/OEM settings; a request for 15-second/5-meter updates is not a delivery guarantee. No stale last-known fix is imported. Mock/simulated fixes are labelled.

Pause/Stop removes listeners. Leaving the screen, backgrounding, opening settings, permission removal/downgrade and provider disabling pause or stop collection. Return/relaunch never automatically restarts it. A previously accepted fix can finish its encrypted save while capture is being stopped; no new fix is accepted after pause. Collection is foreground-only and never runs from login or a server request.

## Local History and Privacy

History is scoped to the server device UUID and encrypted with a separate non-exportable Android Keystore AES-GCM key, fresh IVs and device-specific AAD. Only ciphertext is persisted; no coordinates are logged or sent to the backend. Encryption/file operations run on IO dispatchers. Invalid coordinates/accuracy, stale fixes, future timestamps and duplicate/out-of-order fixes are rejected by pure policy rules.

Keep at most 200 points, newest last, within seven days. Retention is applied when history is read/written, not by a background erasure worker while the app is unused. The entire bounded history is viewable; explicit Delete requires confirmation and capture not running. Unreadable/tampered history is cleared and reported, never treated as plaintext. Uninstall/app-data clearing or key loss makes local history unavailable. Server account deletion does not currently erase local encrypted history; use Delete history before deleting an account or uninstall intentionally. Another account cannot open the old device's history through this screen.

## Preview Installation

New debug APKs use `dev.personal.learning.preview` and the label Personal Device Lab Preview; the release application ID remains `dev.personal.learning`. This deliberately keeps the valued original app/login intact when cloud debug signing keys differ. Sign into the same owner account and approve the Preview installation separately, without a registration invitation. Future Preview debug keys may also differ; do not uninstall a valued installation just to bypass a signing mismatch. Release signing/key continuity remains an operational gate.

## Required Verification

GitHub [Foundation checks run 6](https://github.com/Venugopal116/AndroidPersonalAppLearning/actions/runs/47804376009) at `93eb1ca` passed Android Kotlin compilation, unit tests, lint and debug APK assembly on 2026-12-07 and published `debug-apk`. The source is not device-certified. Pure tests cover invalid fixes, freshness/ordering, bounded/deduplicated retention and background pause. The neighboring Keystore instrumentation suite includes ciphertext persistence/tamper/clear checks using an isolated random location device ID; instrumentation has not run on hosted CI and the suite also clears test session data, so use a disposable Preview installation. Future cloud rebuilds can use the manual `android-only` workflow scope.

On Vivo V27 and an API 33+ test device/emulator, record build commit/API/OEM and verify:

- No location listener on launch/login/entry before explicit Start confirmation.
- Denied permission leaves account/device workflows usable; cancelled consent captures nothing.
- Approximate-only captures through an available network provider, without a precise permission requirement.
- Precise capture, disabled location services, no provider and runtime permission revocation/downgrade fail safely.
- Fresh coordinates, accuracy/timestamp and simulated labels correspond to test input; no raw coordinates in logs/network traffic.
- Pause, Stop, Back, settings, Home, rotation and relaunch leave collection stopped/paused, without automatic resume.
- Bounded history persists encrypted, deletion confirms and clears it, corrupt ciphertext fails closed.
- Font scaling/small screens/portrait and landscape controls remain reachable without overlapping text.

Background location, Room history, configurable synchronization, camera/audio capture, approved media transfer and remote requests remain future phases. The existing backend/Telethon VM needs no restart for this APK-only milestone.