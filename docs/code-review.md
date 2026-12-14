# Code review — December 2026

A review of the whole app after v1.1.0: the service, the web server and its security, the
app screens, detection, storage, the build and CI. The codebase is in good shape: logic is
kept in small, unit-tested JVM classes, comments explain *why*, and earlier reviews already
closed the obvious security holes. What follows is what is left.

Line numbers refer to commit `c8ca401` (master after PR #28).

## Summary

| ID | Finding | Area | Severity | Status |
|---|---|---|---|---|
| [H1](#h1-adaptive-quality-stopped-a-second-after-every-start) | Adaptive quality stopped a second after every start | Service | High | **Fixed in this change** |
| [H2](#h2-state-changing-get-requests-allow-cross-site-requests) | State-changing GET requests allow cross-site requests | Security | High | **Fixed** (`Sec-Fetch-Site` & `Origin: null` checks) |
| [H3](#h3-turning-dashboard-auth-off-exposes-the-rtsp-password) | Turning dashboard auth off exposes the RTSP password | Security | High | **Fixed** |
| [M1](#m1-max-resolution-restarts-the-stream-on-every-start-intent) | "Max" resolution restarts the stream on every start Intent | Service | Medium | Open |
| [M2](#m2-an-empty-password-silently-turns-dashboard-auth-off) | An empty password silently turns dashboard auth off | Security | Medium | **Fixed** |
| [M3](#m3-unvalidated-text-settings-can-break-status) | Unvalidated text settings can break `/status` | Web server | Medium | Partially fixed (JSON escaping in `/status`) |
| [M4](#m4-snapshots-are-compressed-on-the-render-thread) | Snapshots are compressed on the render thread and never recycled | Performance | Medium | Open |
| [M5](#m5-event-storage-has-no-size-limit) | Event storage has no size limit | Storage | Medium | Open |
| [M6](#m6-night-mode-can-flicker-and-trigger-motion-events) | Night mode can flicker the torch and trigger motion events | Detection | Medium | Open |
| [M7](#m7-the-ip-address-is-read-once) | The IP address is read once, at service start | Service | Medium | Open |
| [M8](#m8-the-event-browser-does-io-on-the-main-thread) | The event browser does I/O on the main thread | App | Medium | Open |
| [M9](#m9-the-detector-is-closed-while-it-may-still-be-running) | The detector is closed while it may still be running | Detection | Medium | Open |
| [M10](#m10-audio-preparation-failures-are-ignored) | Audio preparation failures are ignored | Service | Medium | Open |
| [L1–L15](#low-priority) | Smaller improvements | Various | Low | Open |

---

## High

### H1. Adaptive quality stopped a second after every start

**Where:** `CctvServerService.kt:1400-1403` (`updateNightModeSensor`), `onDestroy` at 1434.

Commit `6dec485` (adaptive quality, September 2026) added two teardown lines,
`adaptiveHandler.removeCallbacks(adaptiveRunnable)` and `stopThermalMonitoring()`, meant
for `onDestroy()`. They landed in `updateNightModeSensor()` instead; both functions contain
the same `sensorManager?.unregisterListener(lightSensorListener)` line the change was
anchored to. `updateNightModeSensor()` runs one second after every start Intent and on
every night-mode toggle, so:

- the thermal listener and the once-a-minute battery check were removed almost as soon as
  the service started, so adaptive quality only ever acted on the state at start-up; and
- neither was removed when the service was destroyed, so the runnable kept running
  against a dead service and the thermal listener leaked.

**Fix (in this change):** the two lines are moved to `onDestroy()`.

### H2. State-changing GET requests allow cross-site requests

**Where:** `WebAuth.kt:125` (`isOriginAllowed`), `WebServer.kt:98` (`serve`), every
`/action/*` handler.

`isOriginAllowed` treats a missing `Origin` header, and `Origin: null`, as a non-browser
client and lets the request through. Every `/action/*` endpoint also accepts `GET`. A web
page can send a cross-site `GET` without an `Origin` header just by embedding
`<img src="http://192.168.1.50:8080/action/toggle-stream">`, and a sandboxed iframe sends
`Origin: null`.

**Impact:** any website that someone on the LAN visits can stop the stream, switch the
camera, turn on the microphone, turn off dashboard authentication and so on. With dashboard
authentication off this needs nothing else; with it on, it depends on the browser attaching
cached Basic credentials to the cross-site request.

**Suggested fix:** in `serve()`, before running an `/action/*` handler:

1. Reject requests whose `Sec-Fetch-Site` header is present and is not `same-origin` or
   `none`. Every current browser sends it, including on `<img>` requests; scripts and NVRs
   don't, so they keep working.
2. Treat `Origin: null` as cross-origin for `/action/*`.
3. Later, accept only `POST` for `/action/*` behind a "legacy GET" setting for old scripts.

Add `WebAuthTest` cases for each header combination.

### H3. Turning dashboard auth off exposes the RTSP password

**Where:** `WebServer.kt:324` (`buildRtspUrl`, used by `/status`), and the dashboard HTML.

The dashboard and the RTSP server share one username and password. `/status` returns
`rtspUrl` as `rtsp://user:password@ip:8554/stream`, and the dashboard page shows the same
URL. If a user turns *Secure Web Dashboard* off but keeps RTSP authentication on, anyone on
the network can read the RTSP password from the dashboard or `/status`.

**Suggested fix:** never return the password from the web server. Show and return the URL
without credentials, plus a `rtspAuthEnabled` flag so the dashboard can say a login is
needed. The dashboard's password field is already write-only and can stay as it is.

---

## Medium

### M1. "Max" resolution restarts the stream on every start Intent

**Where:** `CctvServerService.kt:1013` (encoder change check), `:1124` (Max resolved).

"Max" is stored as `0x0`. `startStream()` replaces `videoWidth`/`videoHeight` with the
camera's real maximum, but the next start Intent compares that against the `0x0` it reads
from the extras or saved settings, decides the encoder changed, and restarts the stream.
The app sends a start Intent for most changes, so with "Max" selected even toggling the
timestamp drops every connected client. `/status` also reports the real size, so the
dashboard's resolution list never shows "Max" as selected.

**Suggested fix:** keep the *requested* size (possibly `0x0`) separate from the *resolved*
size, compare requested sizes in `onStartCommand`, and report the requested size in
`/status` along with the resolved one.

### M2. An empty password silently turns dashboard auth off

**Where:** `WebAuth.kt:107` (`isAuthorized`), `WebServer.kt:185` (`/action/set-auth`).

`isAuthorized` deliberately lets every request through when the stored username or
password is empty, so the owner can't be locked out. `/action/set-auth` accepts empty
values, so saving the dashboard's auth form with an empty password field turns
authentication off while the toggle still says it's on.

**Suggested fix:** reject `set-auth` with `400` when it would leave authentication enabled
with an empty username or password, and show the error in the dashboard.

### M3. Unvalidated text settings can break `/status`

**Where:** `CctvServerService.kt:485` (`timestamp_position`), the `timestamp_size` branch,
`/action/set-codec`; `WebServer.kt:260-272` (the `/status` JSON).

`timestamp_position`, `timestamp_size` and `codec` are saved exactly as received, and
`/status` writes them into JSON without escaping. A value containing `"` or a newline makes
`/status` invalid JSON, and the dashboard stops updating until the setting is fixed from the
app.

**Suggested fix:** check each against its allowed values (as `camera_rotation` already
does) and build the `/status` body with `JSONObject` instead of a string template.

### M4. Snapshots are compressed on the render thread

**Where:** `CctvServerService.kt:800` (`takeSnapshot`).

The `takePhoto` callback runs inside RootEncoder's draw loop. It compresses a
full-resolution bitmap to JPEG there, up to twice a second, and never recycles the bitmap
(8 MB at 1080p, 33 MB at 4K). That work competes with rendering frames for the encoder.
The detection thread then decodes the same JPEG again at a lower resolution.

**Suggested fix:** hand the bitmap to a background executor, compress there, then
`recycle()` it. Also create the analysis-size bitmap directly from it (`createScaledBitmap`)
rather than re-decoding the JPEG.

### M5. Event storage has no size limit

**Where:** `EventStore.kt:28` (`DEFAULT_MAX_EVENTS = 2000`).

Events are capped by count and age, not by size. Each event keeps a full-resolution
snapshot, so 2,000 events at 1080p or 4K can use several hundred MB, and nothing checks
free space.

**Suggested fix:** add a byte budget (for example 500 MB, configurable) enforced alongside
the count cap, and skip writing snapshots when free space is low.

### M6. Night mode can flicker and trigger motion events

**Where:** `CctvServerService.kt:1389` (`lux < 10f`); `MotionDetector.kt:77`.

The torch turns on below 10 lux and off at 10 lux or above, with no gap between the two
thresholds and no minimum time between switches. Near the threshold, or when the torch
lights up the sensor, it can flicker. Each switch changes the whole frame's brightness, which
the frame-differencing motion detector reports as motion. Night mode also overwrites
`flashlightEnabled` without saving it, so `/status` shows the automatic state as if it were
the user's setting.

**Suggested fix:** use hysteresis (on below 10 lux, off above 30) with a minimum of about a
minute between switches. Skip motion detection for a frame or two after a torch change, or
normalise frames by their mean brightness. Keep the automatic torch state in its own field.

### M7. The IP address is read once

**Where:** `CctvServerService.kt:302` (`WebServer(this, getIpAddress(), …)`).

The IP address is resolved when the service starts and passed to the web server, which
uses it for `rtspUrl` in `/status`. After a DHCP change or a network switch the dashboard
shows a wrong URL until the service restarts.

**Suggested fix:** resolve it on each `/status` request, or keep it current with a
`ConnectivityManager.NetworkCallback`.

### M8. The event browser does I/O on the main thread

**Where:** `EventsActivity.kt:59` (`listRecentEvents(200)`), `:72` (`decodeFile`).

The events list parses the whole `events.json` on the main thread, and opening an event
decodes its full-resolution snapshot on the main thread with no downsampling. With many
events, or 4K snapshots, this can stutter, trigger an "app not responding" dialog, or run
out of memory.

**Suggested fix:** load the list on a background thread, and decode the detail image with
`inSampleSize` sized to the screen, as `EventsAdapter` already does for thumbnails.

### M9. The detector is closed while it may still be running

**Where:** `CctvServerService.kt:1439-1442` (`onDestroy`).

`detectionExecutor.shutdownNow()` doesn't wait for the running task, and the MediaPipe
detector and the captioner are closed straight afterwards. If a detection is in progress,
native code can be closed under it.

**Suggested fix:** call `awaitTermination` with a short timeout (for example one second)
on both executors before closing the detector and the captioner.

### M10. Audio preparation failures are ignored

**Where:** `CctvServerService.kt:1146` (`prepareAudio`).

The result of `prepareAudio` isn't checked. If the microphone is busy (a call, another
recording app), the stream can fail to start, or start without audio, with nothing shown
to the user.

**Suggested fix:** check the result; on failure call `disableAudio()`, log it, and report
`audioActive: false` in `/status` so the dashboard can say so.

---

## Low priority

| ID | Finding | Where | Suggestion |
|---|---|---|---|
| L1 | `EventStore` reads and rewrites the whole `events.json` for every operation, including each `/events` request | `EventStore.kt:220` | Keep the list in memory and write through, or move to SQLite |
| L2 | A corrupt `events.json` is silently replaced, leaving its snapshot files on disk forever | `EventStore.kt:220` | Delete media files with no matching event in `cleanupExpired()` |
| L3 | The motion baseline isn't reset after a camera switch or stream restart, so the first frame afterwards can register as motion | `MotionDetector.kt:77` | Add `reset()` and call it on switch and restart |
| L4 | "Model Status" reports the detector as not loaded until the first detection, because it loads lazily | `LiteRtObjectDetector.kt:99` | Load in the background at service start, or report "not loaded yet" |
| L5 | The app shows the RTSP URL with the password in it, and the copy button puts the password on the clipboard | `MainActivity.kt:1022` | Mask the password on screen; mark the clip as sensitive (`ClipDescription.EXTRA_IS_SENSITIVE`, Android 13+) |
| L6 | `BootReceiver` doesn't check the overlay permission and passes a `force_software` extra the service no longer reads | `BootReceiver.kt:41`, `:52` | Check `Settings.canDrawOverlays`; drop the dead extra |
| L7 | `/action/set-resolution` accepts any width and height, so a bad request takes the stream down | `WebServer.kt:166` | Accept only sizes the camera reports, plus `0x0` |
| L8 | NanoHTTPD 2.3.1 is unmaintained (2016) and starts a thread per connection without a limit | `WebServer.kt` | Use a bounded `AsyncRunner`, or move to a maintained server |
| L9 | Several AndroidX dependencies are old (core-ktx 1.10.1, appcompat 1.6.1, material 1.10.0, constraintlayout 2.1.4) and there is no Dependabot | `gradle/libs.versions.toml` | Add `.github/dependabot.yml` for Gradle and GitHub Actions, with RootEncoder and RTSP-Server grouped and pinned together |
| L10 | `useLegacyPackaging = true` and `task.md` are left over from the TensorFlow Lite 16 KB workaround; MediaPipe ships 16 KB-aligned libraries | `app/build.gradle.kts:98`, `task.md` | Check native alignment with `zipalign -c -P 16`, drop legacy packaging, and remove or archive `task.md` |
| L11 | The APK grew from 18 MB (March) to 43 MB, mostly MediaPipe, the model and ML Kit | build | ABI splits, and R8 (already on the roadmap) |
| L12 | Instrumented tests are compiled in CI but never run | `.github/workflows/ci.yml` | Add an emulator job (GitHub-hosted runners have KVM) or run them nightly |
| L13 | `LiteRtObjectDetector` now wraps MediaPipe, not LiteRT | `LiteRtObjectDetector.kt` | Rename to `ObjectDetector` or `MediaPipeObjectDetector` |
| L14 | Credentials are stored in plain `SharedPreferences` | `AppPreferences.kt` | Acceptable: excluded from backup and app-private. Revisit if the threat model changes |
| L15 | The dashboard loads the Inter font from Google Fonts, so every viewer's browser contacts Google: an outside request in an app that promises no cloud, and a slow load on networks without internet access | `WebServer.kt` (`buildDashboardHtml`) | **Fixed** — removed Google Fonts `<link>` and switched to the system font stack |

## Suggested order

1. **H2 and H3**: small, contained changes in `WebAuth`/`WebServer` with unit tests, and
   they close the remaining network-facing issues.
2. **M1, M2, M3**: correctness fixes users can hit today.
3. **M4, M8, M9**: performance and stability on low-end phones.
4. **M5, M6, M7, M10**, then the low-priority list.
