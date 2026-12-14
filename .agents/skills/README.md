# Agent skills

Lean, Android-only skill set shared by all agents. `.claude/skills/<name>` are relative
symlinks to the directories here; edit skills only in `.agents/skills/`.

| Skill | Source | Upstream commit |
|---|---|---|
| `compose-state-and-effects` | [chrisbanes/skills](https://github.com/chrisbanes/skills) | `a72326b` |
| `compose-performance` | chrisbanes/skills | `a72326b` |
| `kotlin-concurrency-and-flow` | chrisbanes/skills | `a72326b` |
| `gradle-run` | chrisbanes/skills | `a72326b` |
| `edge-to-edge` | [android/skills](https://github.com/android/skills) `system/` | `3b5552a` |
| `r8-analyzer` | android/skills `performance/` | `3b5552a` |
| `android-intent-security` | android/skills `security/` | `3b5552a` |
| `android-security-guard` | Local (this repo) | — |

All upstream skills are Apache-2.0; each vendored directory carries a `LICENSE.txt` copy.

## Local patches to upstream content

Only the selected chrisbanes skills were installed, so shared references were vendored and links repointed:

- `gradle-run/references/subagent-selection.md` ← upstream `delegation/references/subagent-selection.md`
- `compose-performance/references/modifier-layout.md` ← upstream `compose-component-design/references/modifier-layout.md`
- Links to companion skills that are intentionally not installed (`compose-focus-navigation`,
  `compose-ui-testing-patterns`, `kotlin-control-flow`, `compose-component-design` slot APIs) were turned
  into plain text marked "not installed".

Intentionally skipped: `jetpack-compose-performance` (overlaps `compose-performance`), Wear OS, Android TV,
Media3 Cast, and all web/React/Tailwind skills.
