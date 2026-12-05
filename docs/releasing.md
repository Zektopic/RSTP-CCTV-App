# Releasing

## Pipeline

```mermaid
flowchart TD
    PR["Pull request"] --> CI["CI workflow<br/>self-hosted runner"]
    PR --> DOCS["Docs workflow<br/>diagrams and links"]
    CI --> REVIEW["Review and merge"]
    DOCS --> REVIEW
    REVIEW --> MASTER["master"]
    MASTER --> CI2["CI on master"]
    MASTER --> TAG["Push a v* tag<br/>or run the workflow by hand"]
    TAG --> REL["Android Release workflow"]
    REL --> TEST["Unit tests"]
    TEST --> BUILD["assembleRelease<br/>signed with the release key"]
    BUILD --> GH["GitHub release<br/>APK + generated notes"]
```

## Workflows

| Workflow | Runs on | Trigger | Does |
|---|---|---|---|
| `ci.yml` | Self-hosted `manupa-hnx` | Every pull request, every push to `master`, manual | `testDebugUnitTest`, `lintDebug`, `assembleDebug`, `assembleDebugAndroidTest`; uploads test reports and the debug APK |
| `docs.yml` | GitHub-hosted Ubuntu | Pull requests and pushes that touch Markdown or the docs check | Renders every Mermaid diagram and checks relative links and heading anchors |
| `android-release.yml` | Self-hosted `manupa-hnx` | A pushed `v*` tag, or a manual run with a version name | Unit tests, signed `assembleRelease`, GitHub release with generated notes |

All workflows run with a read-only token; only the release job gets `contents: write`.
The self-hosted runner has to be online for CI and releases. A pull request run takes
about 20 minutes.

## Version numbers

- **`versionName`** comes from the tag: `v1.1.0` gives `1.1.0`. A manual run uses the
  version name you enter.
- **`versionCode`** is the release workflow's run number, which only goes up. Android
  installs a build only over one with a lower `versionCode`, so every release installs
  over the previous one. v1.1.0 is run 27.
- Without either property, local builds default to `versionName` 1.1.0 and
  `versionCode` 1.

## Signing

The release key lives outside the repository. CI reads it from four repository secrets:

| Secret | Contents |
|---|---|
| `RELEASE_KEYSTORE_BASE64` | The keystore, as `base64 -w0 release.jks` |
| `RELEASE_KEYSTORE_PASSWORD` | Keystore password |
| `RELEASE_KEY_ALIAS` | Key alias |
| `RELEASE_KEY_PASSWORD` | Key password |

Locally, put the same values in a git-ignored `keystore.properties`. Without credentials
the build succeeds with an unsigned APK, and the workflow adds a warning. Never commit a
keystore: see [the 1.1.0 signing key change](security.md#the-110-signing-key-change).

## Release checklist

1. Make sure `master` is green in CI and the runner (`manupa-hnx`) is online.
2. Test the change on at least one phone. CI doesn't run the instrumented tests.
3. Pick the version: patch for fixes, minor for features.
4. Tag and push:

   ```bash
   git tag v1.2.0
   git push origin v1.2.0
   ```

5. Watch the *Android Release* run. When it finishes, check that the release has
   `app-release.apk` (not `app-release-unsigned.apk`), and verify the signature:

   ```bash
   apksigner verify --print-certs app-release.apk
   # SHA-256 digest 4931442108f4686af11d47dc65006b814c2482e4a4d94ac07a0127ef0e057c40
   ```

6. Edit the generated notes: add a short list of highlights at the top, and any upgrade
   steps.
7. Close the issues the release resolves, linking to it.
