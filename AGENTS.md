# MikuBox Agent Guidelines

## Commit identity & anonymity

All contributors participate in this repository anonymously under the organization identity.

- Every commit in this repository **must** use `Yuk1Org <admin@yuk1.org>` as both author and committer.
- Do **not** use personal or corporate names/emails, and do **not** add personal `Co-authored-by`, `Signed-off-by`, or similar trailers.
- Do **not** expose personal account usernames in branch names, commit messages, PR/issue bodies, or docs.
- Verify before committing if needed: `git var GIT_AUTHOR_IDENT` and `git var GIT_COMMITTER_IDENT`.

## Agent skills

### Issue tracker

Local markdown files under `.scratch/<feature-slug>/`. See `docs/agents/issue-tracker.md`.

### Triage labels

Canonical defaults (`needs-triage`, `needs-info`, `ready-for-agent`, `ready-for-human`, `wontfix`). See `docs/agents/triage-labels.md`.

### Domain docs

Single-context (`GLOSSARY.md` + `docs/adr/` at repo root). See `docs/agents/domain.md`.
