# Architecture

RTSP CCTV is a single Android app. One foreground service, `CctvServerService`, owns the
camera, the encoders, both network servers and the detection pipeline. The app screen
(`MainActivity`) only edits settings and starts or stops that service.

## Contents

- [Components](#components)
- [Video pipeline](#video-pipeline)
- [Snapshots and detection](#snapshots-and-detection)
- [Settings](#settings)
- [Start-up and restarts](#start-up-and-restarts)
- [Adaptive quality](#adaptive-quality)
- [Threads](#threads)
- [Storage](#storage)

---

## Components

```mermaid
flowchart TD
    subgraph UI["App process: screens"]
        MA["MainActivity<br/>settings screen"]
        EA["EventsActivity<br/>event browser"]
    end

    subgraph SVC["CctvServerService (foreground service)"]
        CAMSTACK["RtspServerCamera2 + OpenGlView<br/>RootEncoder"]
        WEB["WebServer<br/>NanoHTTPD, port 8080"]
        DETECT["MotionDetector<br/>LiteRtObjectDetector (MediaPipe)"]
        CAPTION["EventCaptioner<br/>Gemini Nano via ML Kit"]
        STORE["EventStore"]
        ADAPT["AdaptiveQuality"]
    end

    PREFS[("AppPreferences<br/>SharedPreferences")]
    BOOT["BootReceiver"]

    MA -- "start / Intents" --> SVC
    BOOT -- "start on boot" --> SVC
    MA <-- "read / write / listen" --> PREFS
    SVC <-- "read / write" --> PREFS
    EA --> STORE
    WEB --> STORE
    DETECT --> STORE
    CAPTION --> STORE
```

| Class | Responsibility |
|---|---|
| `CctvServerService` | Lifecycle, camera and stream, applying settings, snapshot loop, detection, notifications |
| `WebServer` | Dashboard HTML, `/status`, `/shot.jpg`, events API, `/action/*` endpoints |
| `WebAuth` | Basic auth parsing, constant-time comparison, origin check, HTML escaping (pure JVM, unit tested) |
| `MainActivity` | Settings screen; keeps itself in sync with saved settings |
| `AppPreferences` | Every saved setting, with defaults and range checks |
| `EncoderProfile`, `CaptureProfile`, `AdaptiveQuality` | Bitrate, capture and throttling arithmetic (pure JVM, unit tested) |
| `StreamFlip` | Maps the user's flip choice onto RootEncoder's camera axes (pure JVM, unit tested) |
| `MotionDetector` | Frame differencing on a 96×96 luma grid |
| `LiteRtObjectDetector` | MediaPipe Tasks object detector (person and animal labels) |
| `EventCaptioner` | Optional Gemini Nano caption for each event |
| `EventStore` | `events.json` plus snapshot files, with retention and a count cap |
| `BootReceiver` | Optional start after reboot, or a "tap to resume" notification |

## Video pipeline

RootEncoder draws every camera frame through OpenGL once, then copies the result to up to
three surfaces: the video encoder, the on-device preview and, on request, a photo surface
used for snapshots.

```mermaid
flowchart TD
    SENSOR["Camera2 sensor"] --> ST["SurfaceTexture"]
    ST --> CR["CameraRender<br/>flip, then rotation"]
    CR --> FILT["Filters<br/>timestamp overlay"]
    FILT --> ENC["Encoder surface"]
    FILT --> PRE["Preview surface<br/>1×1 or 320×240 overlay window"]
    FILT --> PHOTO["Photo surface<br/>takePhoto()"]
    ENC --> MC["MediaCodec<br/>H.264 · H.265 · AV1"]
    MIC["Microphone"] --> AAC["AAC encoder"]
    MC --> RTSP["RTSP server :8554"]
    AAC --> RTSP
    PHOTO --> JPEG["JPEG snapshot"]
```

Points worth knowing:

- **Rotation** is applied by RootEncoder in the camera render, by
  `if (rotation == 0) 270 else rotation - 90` degrees, and the encoder size is swapped for
  90° and 270°. Changing it re-prepares the encoder, which restarts the stream.
- **Flip** uses the camera render's flip (`OpenGlView.setCameraFlip`), which runs before
  the filters, so the timestamp overlay is never mirrored. Because the flip happens before
  the rotation, `StreamFlip` swaps the axes at the 0° and 180° settings. A flip changes
  only a matrix and applies to the next frame.
- **The timestamp overlay** is a `TextObjectFilterRender` whose text is updated once a
  second from the main thread.
- **Snapshots** come from the photo surface, so they show the same rotation, flip and
  overlay as the stream.
- **The preview** is a system overlay window (`SYSTEM_ALERT_WINDOW`). Keeping that surface
  alive is what lets the camera keep running with the app in the background.

## Snapshots and detection

```mermaid
flowchart TD
    TIMER["Snapshot timer<br/>main thread"] --> WANT{"Detection on, or<br/>dashboard watched<br/>in the last 10 s?"}
    WANT -- "no" --> IDLE["Wait the idle interval<br/>(default 3 s)"]
    WANT -- "yes" --> SHOT["takePhoto → JPEG<br/>stored as the current snapshot"]
    SHOT --> NEXT["Wait the active interval<br/>(default 0.5 s, idle interval<br/>under heat or battery pressure)"]
    SHOT --> DEC["Detection thread:<br/>decode at analysis width"]
    DEC --> MOT["Motion: luma difference<br/>vs the previous frame"]
    DEC --> OBJ["MediaPipe: person,<br/>cat, dog, bird, …"]
    MOT --> COOL{"Cooldown for<br/>this event type<br/>passed?"}
    OBJ --> COOL
    COOL -- "yes" --> EVT["EventStore:<br/>event + snapshot file"]
    EVT --> CAPQ["Caption thread:<br/>Gemini Nano, if available"]
    CAPQ --> EVT
```

`/shot.jpg` returns the current snapshot. A request also marks the dashboard as being
watched, which keeps the loop at the active interval while the page is open.

## Settings

Every change goes through `CctvServerService.applySetting(key, value)`, whether it comes
from the dashboard (`/action/set-setting`), the API or the app (`ACTION_SET_SETTING`).
Each branch assigns and saves the value synchronously, then posts only the camera or view
work to the main thread, so `/status` reflects the new value immediately.

The app keeps itself in sync:

```mermaid
sequenceDiagram
    participant D as Dashboard
    participant W as WebServer
    participant S as CctvServerService
    participant P as SharedPreferences
    participant A as MainActivity

    D->>W: POST /action/set-setting?key=flip_horizontal&value=true
    W->>S: applySetting(key, value)
    S->>P: save value
    S-->>S: apply (live, or restart the stream)
    W-->>D: 200 OK
    P-->>A: change listener (only while the screen is visible)
    A->>A: reload every control with listeners muted
    Note over A: Muted listeners mean the reload<br/>never sends anything back to the service
    A->>A: onResume also reloads, for changes made while it was hidden
```

Settings that rebuild the encoder (codec, resolution, rotation, encoder type, bitrate,
frame rate, keyframe interval, audio) restart the stream. Everything else applies live.

## Start-up and restarts

The service is started by the app's server switch, by a settings change that needs a
restart (`restartServer()` in the app sends every on-screen value as Intent extras), or by
`BootReceiver`.

```mermaid
flowchart TD
    INTENT["Start Intent"] --> ACT{"Action?"}
    ACT -- "ACTION_SET_SETTING" --> APPLY["applySetting()"]
    ACT -- "ACTION_TOGGLE_* /<br/>ACTION_SWITCH_CAMERA" --> TOGGLE["Apply directly"]
    ACT -- "ACTION_STOP_SERVER" --> STOP["stopSelf()"]
    ACT -- "none (full start)" --> READ["Read extras and saved settings"]
    READ --> STREAMING{"Already<br/>streaming?"}
    STREAMING -- "no" --> START["Save settings, startStream()"]
    STREAMING -- "yes" --> CHANGED{"Encoder settings<br/>changed?"}
    CHANGED -- "yes" --> RESTART["stopStream(), save, startStream()"]
    CHANGED -- "no" --> LIVE["Update overlay, preview and<br/>detection settings live"]
```

`startStream()` resolves "Max" resolution, works out the bitrate, prepares audio if
enabled, picks the codec and encoder type (falling back to Auto when the device has no
encoder of the requested kind), applies RTSP credentials and the flip, then calls
`prepareVideo`. If that fails, it retries once with H.264.

## Adaptive quality

When enabled, `AdaptiveQuality.plan()` combines the thermal status (Android 10 and later)
with the battery level (ignored while charging) into a bitrate scale and a capture
throttle. The service applies a new plan with `setVideoBitrateOnFly`, which keeps
connected clients, and re-evaluates on every thermal callback and once a minute for the
battery.

> [!NOTE]
> Until the fix in this change, the thermal listener and the once-a-minute check were
> switched off about a second after every start, so adaptive quality only acted on the
> state at start-up. See [code review finding H1](code-review.md#h1-adaptive-quality-stopped-a-second-after-every-start).

## Threads

| Thread | Work |
|---|---|
| Main | Service lifecycle, camera calls, applying settings, the snapshot timer, the timestamp text (1 s), retention cleanup (hourly), adaptive re-check (1 min) |
| NanoHTTPD workers | One per HTTP connection. Settings are assigned and saved here; camera and view work is posted to the main thread |
| RootEncoder GL thread | Rendering, flip, rotation, overlay, and the `takePhoto` callback, which compresses the JPEG |
| Detection executor (1 thread) | Decode, motion detection, MediaPipe, event creation |
| Caption executor (1 thread) | Gemini Nano captions, kept separate because inference can take seconds |
| Events thumbnail pool (2 threads) | Downsampled thumbnails in the event browser |

## Storage

| Data | Where | Limits |
|---|---|---|
| Settings and credentials | `SharedPreferences` (`cctv_app_prefs`) | Excluded from cloud backup and device transfer |
| Events | `files/events/events.json` | 72-hour retention, at most 2,000 events |
| Event snapshots | `files/events/media/<id>_snapshot.jpg` | Deleted with their event |
| Detection model | `assets/detect.tflite` (EfficientDet-Lite0, ~13.8 MB) | Bundled |
