# Security

RTSP CCTV turns a phone into a network camera, so the main risks are someone on the
network watching or controlling it, and someone shipping a tampered app as an update.

## Threat model

| Who | Can | Defended by |
|---|---|---|
| A device on the same network | Reach ports 8554 (RTSP) and 8080 (dashboard and API) | Dashboard authentication on by default with a generated password; optional RTSP authentication |
| A website someone on the LAN visits | Make that person's browser send requests to the phone | Cross-origin requests rejected by `Origin` check; state-changing endpoints reject `Origin: null` and cross-site `Sec-Fetch-Site`; unauthenticated requests reject non-local `Host` headers (DNS-rebinding guard) |
| Someone who can read network traffic | Read credentials and video, because RTSP and HTTP are plaintext | Out of scope for the app: use a trusted network, a VLAN or a VPN. HTTPS is on the roadmap |
| Someone with a copy of an old signing key | Sign an APK that Android accepts as an update | Key replaced in 1.1.0 (see below) |
| Another app on the phone | Read the app's files or settings | Android app sandbox; settings and snapshots are app-private and excluded from backup |

The app makes no outbound connections of its own. It serves the local network only.

## Controls in place

| Control | Where |
|---|---|
| HTTP Basic auth on every dashboard and API request, compared in constant time | `WebAuth.isAuthorized`, `WebServer.serve` |
| A 16-character random password generated on first run (`SecureRandom`, about 93 bits) | `WebAuth.generatePassword`, `AppPreferences.seedCredentialsIfMissing` |
| Cross-origin and CSRF requests rejected using `Origin` and `Sec-Fetch-Site` headers | `WebAuth.isOriginAllowed`, `WebAuth.isRequestAllowed` |
| DNS-rebinding `Host` header guard (only IP literals, `localhost`, and `*.local` allowed while dashboard auth is off) | `WebAuth.isSafeUnauthenticatedHost`, `WebServer.serve` |
| HTTP security headers (`X-Frame-Options: DENY`, `X-Content-Type-Options: nosniff`, `Referrer-Policy: no-referrer`, `Cache-Control: no-store`) | `WebServer.applySecurityHeaders` |
| RTSP password never exposed in `/status` or dashboard HTML; empty credentials rejected while auth is enabled | `WebServer.buildRtspUrl`, `WebServer.processRequest` |
| HTML and JSON escaping of everything settable over the network before it is put into responses | `WebAuth.escapeHtml`, `WebAuth.escapeJson` |
| Zero external requests from the dashboard (system font stack, no Google Fonts) | `WebServer.buildDashboardHtml` |
| Event lookups by exact ID only, so no file paths come from requests | `EventStore` |
| Settings, credentials and snapshots excluded from cloud backup and device transfer | `xml/backup_rules.xml`, `xml/data_extraction_rules.xml` |
| Microphone, start on boot and start on launch all off by default | `AppPreferences` |
| Service and events screen not exported; boot receiver only acts on `BOOT_COMPLETED` | `AndroidManifest.xml` |
| CI workflows with read-only token permissions; only the release job may write | `.github/workflows/*.yml` |
| Release signing key kept out of the repository and passed in as encrypted secrets | `android-release.yml`, `app/build.gradle.kts` |

## The 1.1.0 signing key change

### What happened

On 18 March 2026, commit `6aedcf1` ("Fix broken APK creation in GitHub workflow") added
the release keystore, `app/release.jks`, to this public repository so that CI could sign
releases. `app/build.gradle.kts` also had its store and key passwords as fallback values.
Anyone with a copy of the repository therefore had everything needed to sign an APK as
this app. The release `release-2026-03-18-02-16-46`, downloaded about 600 times, was
signed with that key.

### Why it mattered

Android only accepts an update when it is signed with the same key as the installed app;
that is how it knows the update comes from the same developer. With the key public, anyone
could have built a modified app, for example one that sends the camera feed elsewhere, and
Android would have installed it over the genuine app as an ordinary update.

### What was done

- **August 2026 (PR #13):** the keystore and passwords were removed and a new key created.
  The new key has never been committed; it reaches the release workflow only as the
  repository secrets `RELEASE_KEYSTORE_BASE64`, `RELEASE_KEYSTORE_PASSWORD`,
  `RELEASE_KEY_ALIAS` and `RELEASE_KEY_PASSWORD`. Without them, a build produces an
  unsigned APK instead of falling back to a committed key.
- **The old key still exists in the public git history.** History can't be withdrawn from
  a public repository, which is why the key had to be replaced rather than just deleted.
- **December 2026:** v1.1.0, the first release signed with the new key, was published, and
  all 20 older releases were deleted from GitHub so they can't be installed by mistake.

### Which builds are affected

| Releases | Signed with | Certificate |
|---|---|---|
| `V0.1` (28 January 2026) to `release-2026-03-14-15-49-26` | The CI machine's Android debug key | Varies |
| `release-2026-03-18-02-16-46` | The leaked key | `CN=RTSP CCTV App, O=Open Source, C=US`, SHA-256 `69:C3:55:D2:55:C0:06:B0:E6:A4:1B:59:07:AD:B4:DB:E8:25:DA:0A:44:B0:8C:FF:8A:56:3B:A9:E3:29:0D:F4` |
| `v1.1.0` and later | The new release key | `CN=Zektopic, OU=RSTP-CCTV-App, O=Zektopic, C=LK`, SHA-256 below |

Users of any older build must uninstall it before installing 1.1.0. Android refuses to
update across a key change (*App not installed*, or `INSTALL_FAILED_UPDATE_INCOMPATIBLE`
over adb), and uninstalling resets the app's settings.

### Verifying an APK

```text
49:31:44:21:08:F4:68:6A:F1:1D:47:DC:65:00:6B:81:4C:24:82:E4:A4:D9:4A:C0:7A:01:27:EF:0E:05:7C:40
```

```bash
apksigner verify --print-certs app-release.apk
# Signer #1 certificate SHA-256 digest: 4931442108f4686af11d47dc65006b814c2482e4a4d94ac07a0127ef0e057c40
```

## Open security work

From the [code review](code-review.md):

1. **[L5](code-review.md#low-priority):** mask the password in the app and mark the
   clipboard entry as sensitive.
2. HTTPS for the dashboard (roadmap).

Previously open items **[H2](code-review.md#h2-state-changing-get-requests-allow-cross-site-requests)**,
**[H3](code-review.md#h3-turning-dashboard-auth-off-exposes-the-rtsp-password)**,
**[M2](code-review.md#m2-an-empty-password-silently-turns-dashboard-auth-off)**, and
**[L15](code-review.md#low-priority)** have been addressed in `WebAuth` and `WebServer`.

## Reporting a vulnerability

Please open a
[private security advisory](https://github.com/Zektopic/RSTP-CCTV-App/security/advisories/new)
rather than a public issue.
