# RTSP CCTV documentation

Reference material behind the project [README](../README.md).

| Document | What's in it |
|---|---|
| [Architecture](architecture.md) | Components, the video and detection pipelines, how settings stay in sync, the start-up path and the threading model, with diagrams |
| [Code review](code-review.md) | A full review of the code as of December 2026: bugs, security issues and improvements, ranked, with file and line references and suggested fixes |
| [Security](security.md) | Threat model, the controls in place, the 1.1.0 signing key change in detail, and open security work |
| [Releasing](releasing.md) | How CI and releases work, version numbers, signing, verifying an APK, and a release checklist |

Diagrams are written in [Mermaid](https://mermaid.js.org/), which GitHub renders in
place. The **Docs** workflow (`.github/workflows/docs.yml`) renders every diagram and
checks every relative link and heading anchor in the Markdown files on each pull request,
so a broken diagram or link fails CI instead of reaching the README.

To run the same check locally:

```bash
python3 .github/scripts/check_docs.py --extract-to /tmp/mermaid
npx -y @mermaid-js/mermaid-cli@11.4.2 -i /tmp/mermaid/<file>.mmd -o /tmp/mermaid/out.svg
```
