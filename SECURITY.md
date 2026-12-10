# Security Policy

## Supported Versions

Only the latest release / `HEAD` of the default branch is supported with security updates. Older snapshots may not receive fixes — please upgrade before reporting.

## Reporting a Vulnerability

Please **do not** open a public issue for security vulnerabilities.

Report privately via GitHub: **Security → Report a vulnerability** (Private Vulnerability Reporting) on this repository. Include:

- Affected version / commit
- Steps to reproduce or proof-of-concept
- Impact assessment (confidentiality / integrity / availability)

You can expect an initial acknowledgement within 7 days. Confirmed issues will be patched on a priority basis and credited in the release notes (unless you prefer anonymity).

## Scope Notes

- Never commit secrets (`.env`, API keys, certificates). If a secret was committed, rotate it immediately — removing it from history alone is not sufficient.
- Dependencies are monitored via Dependabot; see `.github/dependabot.yml`.
