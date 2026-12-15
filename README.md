<div align="center">

<img src="docs/logo.png" width="128" alt="RTSP CCTV logo"/>

# RTSP CCTV

**Turn a spare Android phone into a private, standards-based security camera.**

An RTSP server, a web dashboard and on-device motion and person detection in one app.
Works with VLC, OBS, Frigate, Home Assistant and any NVR. No cloud, no account, no
subscription — every frame stays on your network.

[![CI](https://github.com/Zektopic/RSTP-CCTV-App/actions/workflows/ci.yml/badge.svg)](https://github.com/Zektopic/RSTP-CCTV-App/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/Zektopic/RSTP-CCTV-App?sort=semver)](https://github.com/Zektopic/RSTP-CCTV-App/releases/latest)
[![Android](https://img.shields.io/badge/Android-7.0%2B-3DDC84?logo=android&logoColor=white)](#requirements)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.x-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![License: MIT](https://img.shields.io/badge/license-MIT-green)](LICENSE)

[**Download**](https://github.com/Zektopic/RSTP-CCTV-App/releases/latest) ·
[Quick start](#quick-start) ·
[Configuration](#configuration) ·
[HTTP API](#http-api) ·
[Security](#security) ·
[Build](#building-from-source)

</div>

---

## Contents

- [Overview](#overview)
- [Features](#features)
- [Requirements](#requirements)
- [Quick start](#quick-start)
- [Connecting a client](#connecting-a-client)
- [Configuration](#configuration)
- [Architecture](#architecture)
- [Security](#security)
- [HTTP API](#http-api)
- [Permissions](#permissions)
- [Object detection](#object-detection)
- [Building from source](#building-from-source)
- [Troubleshooting](#troubleshooting)
- [Roadmap](#roadmap)
- [Contributing](#contributing)
- [License](#license)
- [Further documentation](docs/README.md)

---

## Overview

An old phone already has what a security camera needs: a good sensor, a hardware
H.264/H.265 encoder, Wi-Fi, a battery that works as a UPS, and a torch for the night.
RTSP CCTV turns that hardware into a camera that any NVR can record, and adds a
browser dashboard and on-device detection on top.

Everything runs locally in one foreground service. The app sends nothing to the
internet.

---

## Features

**Streaming**
- RTSP server on port `8554` with low latency over Wi-Fi
- Hardware-accelerated **H.264, H.265 (HEVC) and AV1**, falling back to H.264 when the
  device can't prepare the chosen codec
- Resolutions from 640×480 up to the camera's maximum (capped at 4K), with the bitrate
  scaled to match
- Optional microphone audio, off by default
- Keeps streaming in the background and with the screen off

**Camera**
- Front and back camera switching from the app, the dashboard or the API
- **Rotation** in 90° steps and **horizontal / vertical flip**, for example to fix a
  mirrored front camera
- Torch control, plus a **night mode** that turns the torch on from the ambient light
  sensor
- Timestamp and date overlay in any corner, in three sizes

**Detection and events**
- **Motion detection** with adjustable sensitivity and cooldown
- **Person and animal detection** with MediaPipe Tasks; a COCO model is bundled
- **Event captions** in plain language from Gemini Nano, on devices with AICore
- Event store with snapshots, a 72-hour retention window and a hard event cap
- In-app event browser and a Frigate-style JSON events API

**Dashboard and control**
- Web dashboard on port `8080`: live view, every setting, battery and Wi-Fi status
- HTTP API for scripts and NVR integrations
- **Adaptive quality** that lowers the bitrate when the phone gets hot or the battery runs
  low
- Advanced encoder and capture tuning, hidden until you ask for it

---

## Requirements

| | |
|---|---|
| **Android** | 7.0 (API 24) or newer; targets Android 16 (API 36) |
| **Hardware** | A working camera. A hardware encoder is strongly recommended. |
| **Network** | Phone and viewer on the same network, or connected through a VPN |
| **Power** | Keep the phone on a charger; encoding video is a heavy, sustained load |

---

## Quick start

1. **Install** the latest APK from
   [Releases](https://github.com/Zektopic/RSTP-CCTV-App/releases/latest), or
   [build it yourself](#building-from-source).
2. **Grant permissions** on first launch: *Camera* and *Display over other apps*. The
   second one keeps the camera surface alive in the background. *Notifications* and
   *Microphone* are optional.
3. **Note the dashboard password.** On first run the app generates a random password for
   the web dashboard. It is shown under *Authentication* at any time.
4. **Pick a resolution and codec**, and any overlays you want.
5. **Turn on the server.** The app shows the RTSP and dashboard URLs.
6. **Connect** from a client on the same network.

> [!IMPORTANT]
> **Upgrading from a release older than 1.1.0?** Uninstall it first. The signing key
> changed in 1.1.0 (see [why](#signing-key-change-in-110)), and Android refuses to update
> an app across a key change.

---

## Connecting a client

```text
rtsp://<phone-ip>:8554/stream                 # RTSP authentication off (default)
rtsp://<user>:<pass>@<phone-ip>:8554/stream   # RTSP authentication on
http://<phone-ip>:8080                        # web dashboard
```

| Client | How |
|---|---|
| **VLC** | *Media → Open Network Stream*, then paste the RTSP URL |
| **ffplay** | `ffplay -fflags nobuffer rtsp://<phone-ip>:8554/stream` |
| **OBS** | Add a *Media Source*, untick *Local File*, paste the URL |
| **Home Assistant** | *Generic Camera* integration, or `go2rtc` |
| **Frigate** | Add the URL as an `ffmpeg` input, as below |

```yaml
# Frigate
cameras:
  phone:
    ffmpeg:
      inputs:
        - path: rtsp://<user>:<pass>@<phone-ip>:8554/stream
          roles: [detect, record]
```

---

## Configuration

Settings live in the app, and almost all of them are also on the web dashboard and in the
[HTTP API](#http-api); the three stay in sync. Audio, motion sensitivity and the event
cooldown are set in the app or through the API, and the start-up options in the app
only. Most settings apply immediately; those that rebuild the encoder briefly restart
the stream.

| Setting | Applies | Notes |
|---|---|---|
| Codec, resolution, rotation | Restarts stream | |
| Flip horizontally / vertically | Live | Covers the stream, snapshots and preview |
| Audio | Restarts stream | Needs the microphone permission |
| Timestamp and date overlay | Live | Position and size too |
| Torch, night mode | Live | |
| On-device preview | Live | |
| Detection, sensitivity, cooldown | Live | |
| Dashboard authentication | Live | |
| RTSP credentials | Live | Applied to the RTSP server directly |
| Adaptive quality | Live | Scales the bitrate on the fly |
| Encoder type, bitrate, frame rate, keyframe interval | Restarts stream | Advanced |
| Capture interval, analysis width, JPEG quality | Live | Advanced |

### Advanced settings

Encoder and capture tuning lives in a hidden **Advanced** section, because some values
can stop the stream on hardware that won't honour them. To reveal it, **tap the version
row seven times**, the same gesture Android uses for developer options. *Reset advanced
settings* restores the defaults.

---

## Architecture

Everything runs inside one foreground service on the phone.

```mermaid
flowchart TD
    CAM["Camera2"] --> GL["OpenGL pipeline<br/>rotation · flip · timestamp overlay"]
    MIC["Microphone<br/>(optional)"] --> AAC["AAC audio encoder"]
    GL --> VENC["Hardware video encoder<br/>H.264 · H.265 · AV1"]
    GL --> SNAP["JPEG snapshot loop<br/>slows down when idle"]
    VENC --> RTSP["RTSP server<br/>port 8554"]
    AAC --> RTSP
    SNAP --> DET["Detection<br/>motion · person · animal"]
    DET --> STORE[("Event store<br/>JSON + snapshots")]
    DET --> CAP["Gemini Nano caption<br/>(supported devices)"]
    CAP -. adds caption .-> STORE
    SNAP --> WEB["Web server · port 8080<br/>dashboard · HTTP API"]
    STORE --> WEB
    AQ["Adaptive quality<br/>heat · battery"] -. bitrate .-> VENC
    RTSP --> NVR["VLC · OBS · Frigate · NVR"]
    WEB --> BROWSER["Browser · scripts"]
```

The RTSP stream comes straight off the hardware encoder. The dashboard, detection and
event snapshots share one JPEG capture loop, taken from the same OpenGL pipeline, so
snapshots show the same rotation, flip and overlay as the stream. The loop slows down
when nobody is watching and detection is off.

### How settings flow

The app, the dashboard and the HTTP API all change settings through the same function in
the service, and the app re-reads saved settings whenever they change, so the three
never disagree.

```mermaid
flowchart TD
    APP["App screen"] -- "Intent" --> SVC
    DASH["Web dashboard"] -- "/action/set-setting" --> SVC
    API["Scripts · NVR"] -- "HTTP API" --> SVC
    SVC["Service<br/>applySetting()"] --> PREFS[("Saved settings")]
    PREFS -- "change listener" --> APP
    SVC --> LIVE["Applied live<br/>most settings"]
    SVC --> RESTART["Stream restart<br/>encoder settings only"]
```

More diagrams, the threading model and a full code review are in [`docs/`](docs/README.md).

| Component | File |
|---|---|
| Foreground service, camera and stream lifecycle | `CctvServerService.kt` |
| HTTP server, dashboard and events API | `WebServer.kt` |
| Authentication, CSRF protection and HTML escaping | `WebAuth.kt` |
| Motion detection | `MotionDetector.kt` |
| Object detection | `LiteRtObjectDetector.kt` |
| Event captions (Gemini Nano) | `EventCaptioner.kt` |
| Event persistence and retention | `EventStore.kt` |
| Encoder and capture tuning, adaptive quality | `EncoderProfile.kt`, `CaptureProfile.kt`, `AdaptiveQuality.kt` |
| Picture flip | `StreamFlip.kt` |
| Settings | `AppPreferences.kt` |

---

## Security

This app puts a camera on your network, and its defaults reflect that.

| Control | Default | Notes |
|---|---|---|
| Dashboard authentication | **On** | HTTP Basic, with a strong password generated on first run |
| RTSP authentication | Off | Enable under *Authentication*; password is never returned by `/status` or the dashboard |
| Cross-origin & CSRF checks | **Enforced** | Cross-origin `Origin` headers, `Origin: null` on mutations, and cross-site `Sec-Fetch-Site` on `/action/*` are rejected |
| HTTP security headers | **On** | Responses set `X-Frame-Options: DENY`, `X-Content-Type-Options: nosniff`, `Referrer-Policy: no-referrer`, and `Cache-Control: no-store` |
| Zero external requests | **On** | The dashboard uses system fonts and makes no outbound requests (no Google Fonts or third-party CDNs) |
| Cloud backup of credentials | **Excluded** | Preferences and snapshots are left out of Auto Backup and device transfer |
| Microphone | **Off** | Only claimed when you turn audio on |
| Start on boot | **Off** | Opt-in |
| Start when the app opens | **Off** | Opt-in |

> [!WARNING]
> - **Never port-forward this app to the internet.** RTSP and HTTP are both plaintext,
>   with no TLS. Use a VPN such as WireGuard or Tailscale to reach the camera from outside.
> - **Keep dashboard authentication on** unless you fully trust the network. Without it,
>   anyone who can reach port 8080 can watch the camera and change its settings.
> - **Put the phone on an IoT VLAN or guest network** if your router supports one.

### Signing key change in 1.1.0

> [!WARNING]
> **Uninstall any build older than 1.1.0 before installing 1.1.0 or later.** Android
> will not update an app across a change of signing key: the install fails with *App not
> installed* (`INSTALL_FAILED_UPDATE_INCOMPATIBLE` over adb). Uninstalling resets the
> app's settings, so the RTSP and dashboard passwords need to be set again.

**What happened.** On 18 March 2026, to fix a broken release build, the release keystore
(`app/release.jks`) was committed to this public repository, with its passwords as
fallback values in `app/build.gradle.kts`. Anyone with a copy of the repository had
everything needed to sign an APK as this app.

**Why it matters.** Android accepts an update only when it is signed with the same key as
the installed app; that is how it knows the update comes from the same developer. With
the key public, anyone could have built a modified version, for example one that sends
the camera feed somewhere else, and Android would have installed it over the genuine app
as an ordinary update.

**What was done.** In August 2026 the keystore and the passwords were removed from the
repository and a new key was created
([#13](https://github.com/Zektopic/RSTP-CCTV-App/pull/13)). The new key has never been
committed: it lives outside the repository and reaches the release workflow only as
encrypted repository secrets. The old key is still readable in the public git history and
cannot be withdrawn, which is why replacing it was the only fix.

**Which builds are affected.** Every release published before 1.1.0 is signed with a
different key from 1.1.0, so all of them need the uninstall. Those 20 releases were
removed from GitHub in December 2026 so they can't be installed by mistake:

| Releases | Signed with |
|---|---|
| `V0.1` (28 January 2026) to `release-2026-03-14-15-49-26` | The build machine's Android debug key |
| `release-2026-03-18-02-16-46` | The leaked key |
| `v1.1.0` and later | The new release key |

Only download the app from this repository's
[Releases](https://github.com/Zektopic/RSTP-CCTV-App/releases) page, and treat any copy of
a pre-1.1.0 build from anywhere else as untrusted.

**Verifying an APK.** Releases from 1.1.0 on are signed by
`CN=Zektopic, OU=RSTP-CCTV-App, O=Zektopic, C=LK`, with this SHA-256 certificate
fingerprint:

```text
49:31:44:21:08:F4:68:6A:F1:1D:47:DC:65:00:6B:81:4C:24:82:E4:A4:D9:4A:C0:7A:01:27:EF:0E:05:7C:40
```

Check it with `apksigner verify --print-certs app-release.apk`, from the Android SDK
build tools.

### Reporting a vulnerability

See [SECURITY.md](SECURITY.md) for the full disclosure policy, or open a
[private security advisory](https://github.com/Zektopic/RSTP-CCTV-App/security/advisories/new)
rather than a public issue.

---

## HTTP API

Base URL: `http://<phone-ip>:8080`.

- **Authentication.** With the dashboard secured (the default), every endpoint needs HTTP
  Basic credentials and returns `401` without them.
- **Methods.** State-changing endpoints accept `POST` (preferred) and `GET` (kept for
  existing scripts and NVR integrations).
- **Origin & Fetch Metadata checks.** Cross-origin `Origin` headers get `403`. State-changing
  endpoints (`/action/*`, `/server/*`, `POST`/`PUT`) also reject `Origin: null` and any
  present `Sec-Fetch-Site` value other than `same-origin` or `none`.

```bash
curl -u admin:<password> http://192.168.1.50:8080/status
curl -u admin:<password> -X POST \
  "http://192.168.1.50:8080/action/set-setting?key=flip_horizontal&value=true"
```

### Read

| Endpoint | Returns |
|---|---|
| `GET /` | The dashboard |
| `GET /shot.jpg` | The current JPEG snapshot |
| `GET /status` | JSON: streaming state, codec, resolution, every setting, battery, Wi-Fi |
| `GET /events?since=<epoch_ms>&limit=<n>` | Stored events, newest first. `limit` defaults to 100, maximum 500 |
| `GET /events/<id>` | One event |
| `GET /events/<id>/snapshot.jpg` | That event's snapshot |
| `GET /events/<id>/clip.mp4` | Reserved; clip recording is not implemented yet |

### Write

| Endpoint | Parameters |
|---|---|
| `POST /action/toggle-stream` | — |
| `POST /action/switch-camera` | — |
| `POST /action/keyframe` (alias `/api/keyframe`) | — (requests an immediate IDR keyframe; returns `409` if not streaming) |
| `POST /action/set-codec` | `codec=H264\|H265\|AV1` |
| `POST /action/set-resolution` | `w=<int>&h=<int>` (`0x0` = camera maximum) |
| `POST /action/set-setting` | `key=<key>&value=<value>`, keys below |
| `POST /action/set-auth` | `enabled=<bool>&username=<s>&password=<s>` |
| `POST /action/create-test-event` | — |

<details>
<summary><b>Keys accepted by <code>/action/set-setting</code></b></summary>

Out-of-range numbers are clamped to the nearest allowed value.

| Key | Value | Meaning |
|---|---|---|
| `camera_rotation` | `0` \| `90` \| `180` \| `270` | Clockwise rotation of the stream |
| `flip_horizontal` | bool | Mirror left and right, e.g. for a mirrored front camera |
| `flip_vertical` | bool | Mirror top and bottom |
| `show_timestamp` | bool | Time overlay |
| `show_date` | bool | Date overlay |
| `timestamp_position` | `Top Left` \| `Top Right` \| `Bottom Left` \| `Bottom Right` | Overlay corner |
| `timestamp_size` | `Small` \| `Medium` \| `Large` | Overlay text size |
| `flashlight_enabled` | bool | Torch |
| `night_mode_enabled` | bool | Torch driven by the ambient light sensor |
| `show_preview` | bool | On-device preview overlay |
| `audio_enabled` | bool | Microphone audio in the stream |
| `web_auth_enabled` | bool | Require authentication on port 8080 |
| `detection_enabled` | bool | Detection master switch |
| `motion_detection_enabled` | bool | Motion detection |
| `object_detection_enabled` | bool | Person and animal detection |
| `motion_sensitivity` | `1`–`10` | Higher triggers on smaller changes |
| `detection_cooldown_seconds` | `1`–`600` | Minimum gap between two events of one type |
| `adaptive_quality_enabled` | bool | Lower the bitrate when hot or on low battery |
| `encoder_implementation` | `auto` \| `hardware` \| `software` \| `cbr` | Encoder choice; `cbr` prefers constant bitrate |
| `bitrate_kbps` | `0` or `200`–`40000` | Pinned bitrate; `0` picks one from resolution, frame rate and codec |
| `video_fps` | `5`–`60` | Frame rate |
| `keyframe_interval_seconds` | `1`–`10` | Keyframe interval |
| `active_snapshot_interval_ms` | `200`–`5000` | Capture interval while someone is watching or detection is on |
| `idle_snapshot_interval_ms` | `1000`–`30000` | Capture interval when idle |
| `analysis_width` | `240`–`1280` | Width of the frames detection runs on |
| `snapshot_jpeg_quality` | `20`–`95` | JPEG quality of snapshots |
| `force_software` | bool | Legacy; prefer `encoder_implementation` |

</details>

<details>
<summary><b>Example <code>/events</code> response</b></summary>

```json
{
  "events": [
    {
      "id": "2f1c8e40-9a3b-4c21-b0d5-7e6f5a4c3b21",
      "type": "person",
      "score": 0.87,
      "start_time": 1755368400000,
      "end_time": 1755368400000,
      "snapshot": "2f1c8e40-9a3b-4c21-b0d5-7e6f5a4c3b21_snapshot.jpg",
      "has_snapshot": true,
      "has_clip": false,
      "created_at": 1755368400000
    }
  ],
  "count": 1
}
```

</details>

---

## Permissions

| Permission | Required | Why |
|---|---|---|
| `CAMERA` | **Yes** | Capturing video; the server won't start without it |
| `SYSTEM_ALERT_WINDOW` | **Yes** | The camera renders into an off-screen overlay surface, which keeps encoding alive in the background |
| `INTERNET`, `ACCESS_NETWORK_STATE` | Yes | Running the local RTSP and HTTP servers and showing the device IP |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CAMERA` | Yes | Long-running capture |
| `RECORD_AUDIO`, `FOREGROUND_SERVICE_MICROPHONE` | With audio on | The microphone is only claimed when you enable audio |
| `POST_NOTIFICATIONS` | Recommended | Android 13+; without it you lose the notification showing the camera is live |
| `RECEIVE_BOOT_COMPLETED` | With start-on-boot | Restarting after a reboot |
| `ACCESS_WIFI_STATE` | Optional | Wi-Fi signal on the dashboard |

The network permissions serve your local network only. Nothing is sent anywhere else.

---

## Object detection

**No setup needed.** Motion detection and person/animal detection both work on a fresh
install.

The bundled model is
[EfficientDet-Lite0](https://ai.google.dev/edge/mediapipe/solutions/vision/object_detector)
(float32, COCO classes, about 13.8 MB), published by Google for MediaPipe Tasks under
Apache-2.0. Attribution is in `app/src/main/assets/DETECT_MODEL_README.txt`.

To use another model, replace `app/src/main/assets/detect.tflite` and rebuild. The model
must carry **TFLite Metadata**: MediaPipe reads the labels from it, and a bare model
fails to load.

The dashboard's *Model Status* row shows whether the model loaded. Recognised labels are
`person`, `cat`, `dog`, `bird`, `horse`, `sheep` and `cow`, with a detection threshold of
`0.45`.

---

## Building from source

**Requirements:** JDK 21 and the Android SDK with API 36. Android Studio (Ladybug or
newer) or the command line both work.

```bash
git clone https://github.com/Zektopic/RSTP-CCTV-App.git
cd RSTP-CCTV-App

./gradlew testDebugUnitTest          # JVM unit tests
./gradlew lintDebug
./gradlew assembleDebug              # → app/build/outputs/apk/debug/
./gradlew assembleDebugAndroidTest   # compiles the instrumented tests
```

These four tasks are exactly what CI runs on every pull request.

### Signed release builds

The release keystore is not in this repository. Provide the credentials in one of two
ways.

**Locally:** create a git-ignored `keystore.properties` in the repository root:

```properties
storeFile=/absolute/path/to/release.jks
storePassword=...
keyAlias=release
keyPassword=...
```

**In CI:** set these repository secrets.

| Secret | Contents |
|---|---|
| `RELEASE_KEYSTORE_BASE64` | Output of `base64 -w0 release.jks` |
| `RELEASE_KEYSTORE_PASSWORD` | Keystore password |
| `RELEASE_KEY_ALIAS` | Key alias |
| `RELEASE_KEY_PASSWORD` | Key password |

Without credentials the build still succeeds and produces `app-release-unsigned.apk`, so
forks and pull requests never depend on secrets.

### Publishing a release

Push a version tag, or run the *Android Release* workflow by hand:

```bash
git tag v1.2.0
git push origin v1.2.0
```

The workflow runs the unit tests, builds a signed APK and publishes a GitHub release with
generated notes. `versionName` comes from the tag and `versionCode` from the workflow run
number, so every release installs over the previous one.

> [!NOTE]
> Dependency versions are pinned in `gradle/libs.versions.toml`. Don't reintroduce
> `master-SNAPSHOT` coordinates: a moving snapshot once upgraded RootEncoder underneath
> the project and broke a build whose CI had already passed.

### Verifying on a real device

With the server streaming on a phone and `curl`, `ffprobe`, and `ffmpeg` installed on your
computer, run the end-to-end verification script over Wi-Fi or USB:

```bash
# Over Wi-Fi (checks /status, 401/403 security controls, /shot.jpg, and RTSP over TCP + UDP)
tools/verify_stream.sh 192.168.1.50 admin:<password>

# Over USB using adb port forwarding (TCP only)
tools/verify_stream.sh --adb admin:<password>
```

---

## Troubleshooting

<details>
<summary><b>The server won't start</b></summary>

Check that both *Camera* and *Display over other apps* are granted. The overlay
permission isn't a normal runtime permission; enable it under
*Settings → Apps → RTSP CCTV → Display over other apps*.
</details>

<details>
<summary><b>The stream is black, or the client can't connect</b></summary>

- Make sure the phone and the client are on the same network, and that the network
  doesn't use AP isolation (common on guest Wi-Fi).
- Try 640×480 with H.264 first. Some devices can't prepare H.265 or AV1 at high
  resolutions.
- Check that the app's notification is still showing. If it's gone, Android stopped the
  service.
</details>

<details>
<summary><b>The picture is mirrored or upside down</b></summary>

Front cameras often produce a mirrored image. Turn on *Flip horizontally* in the Video
section or on the dashboard. Use *Rotation* for a phone mounted sideways or upside down,
and *Flip vertically* for a picture that is mirrored top to bottom. Flips apply
immediately, without restarting the stream.
</details>

<details>
<summary><b>The dashboard asks for a password I don't have</b></summary>

Open the app and look under *Authentication*; the generated username and password are
shown there. You can also turn *Secure Web Dashboard* off, but that leaves the camera
open to everyone on the network.
</details>

<details>
<summary><b>Streaming stops when the screen turns off</b></summary>

This is aggressive OEM battery management, worst on Xiaomi/MIUI, Huawei, Oppo and
Samsung. Turn off battery optimisation for the app, and on Xiaomi also enable
*Autostart*. [dontkillmyapp.com](https://dontkillmyapp.com) has steps for each vendor.
</details>

<details>
<summary><b>Start on boot doesn't work</b></summary>

Android 14 and later block background components from starting a camera foreground
service. The app detects this and posts a *tap to resume* notification instead of
crashing. Some OEMs block autostart entirely, whatever the setting.
</details>

<details>
<summary><b>Person detection stays unavailable</b></summary>

`detect.tflite` is missing or has no TFLite Metadata; see
[Object detection](#object-detection). Motion detection is unaffected.
</details>

---

## Roadmap

- [ ] Clip recording (`/events/<id>/clip.mp4` is reserved)
- [ ] HTTPS for the dashboard, so credentials aren't sent in plaintext
- [ ] R8 for release builds (needs keep rules for MediaPipe and RootEncoder, plus
      on-device verification)
- [ ] ONVIF discovery, so NVRs find the camera automatically
- [ ] Continuous recording with a rolling buffer
- [ ] Managing several cameras from one dashboard
- [x] 16 KB page-size support: detection moved from `tensorflow-lite-task-vision` to
      MediaPipe Tasks, whose native library is 16 KB aligned

---

## Contributing

Issues and pull requests are welcome.

- Run the four Gradle tasks under [Building from source](#building-from-source) before
  opening a pull request; CI runs the same ones.
- Add JVM tests for logic that can run without Android. Keeping that logic free of
  Android imports, as in `WebAuth`, `MotionDetector`, `EventStore` and `StreamFlip`, is
  deliberate.
- Never commit keystores, passwords or `keystore.properties`.

---

## License

Released under the [MIT License](LICENSE). You may use, modify and redistribute this
software, including commercially, as long as the copyright notice and licence text are
kept.

The dependencies below are licensed under Apache-2.0 and remain under their own terms.

**Built with**
[RootEncoder](https://github.com/pedroSG94/RootEncoder) and
[RTSP-Server](https://github.com/pedroSG94/RTSP-Server) by pedroSG94,
[NanoHTTPD](https://github.com/NanoHttpd/nanohttpd),
[MediaPipe Tasks](https://ai.google.dev/edge/mediapipe/solutions/vision/object_detector)
and [ML Kit GenAI](https://developers.google.com/ml-kit/genai) (Gemini Nano captions).
