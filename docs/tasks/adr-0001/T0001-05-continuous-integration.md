# T0001-05 — Continuous integration (GitHub Actions)

| Field | Value |
| --- | --- |
| ADR | [0001 — Module and deployment boundaries](../../adr/0001-module-and-deployment-boundaries.md) |
| Decision package | — (Accepted ADR, no Gate-A package; added as standing engineering policy 2026-09-01) |
| Bundle | Foundational |
| Type | Build |
| Status | Implemented |
| Depends on | T0001-01 |

## Scope

Add a GitHub Actions workflow that builds and tests the whole Gradle project (root project plus every subproject) on every push and pull request against `main`, using the project's pinned JDK 25 toolchain. This is the first task in the standing "CI verifies every commit" policy — every later task's `Implemented` status should be backed by a green CI run, not only a local `./gradlew` invocation.

## Implementation notes

`.github/workflows/ci.yml`: checks out the repo, sets up Temurin JDK 25 via `actions/setup-java@v4`, sets up Gradle via `gradle/actions/setup-gradle@v4` (handles dependency/build-cache caching automatically — no hand-rolled `actions/cache` needed), then runs `./gradlew build --console=plain`, which builds and tests every subproject plus the existing root-project benchmark. `permissions: contents: read` is set explicitly (least privilege; the workflow doesn't need to write anything). A CI badge was added to the top of `README.md` linking to the workflow's Actions page.

Verified locally (not committed): introduced a deliberate Kotlin syntax error in `storage-engine`, ran `./gradlew build`, confirmed `BUILD FAILED` with a compile-error message, then reverted the file to its exact prior committed state (confirmed via `git status`/`git diff` showing no residual change) before this commit.

## Acceptance criteria

- [x] Workflow triggers on push to `main` and on pull requests.
- [x] Workflow sets up the correct JDK (25) and runs `./gradlew build` (compiles and tests every module, including the existing root-project benchmark).
- [x] Gradle dependencies are cached between runs (`gradle/actions/setup-gradle@v4`'s built-in caching).
- [x] A deliberately broken build was verified locally to fail the same `./gradlew build` command CI runs, then reverted before commit.
- [x] Workflow status is visible via the README badge in addition to the Actions/checks tab.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from the owner's standing CI requirement. |
| 2026-09-01 | implementer | Implemented | `.github/workflows/ci.yml` added; local broken-build verification passed and was reverted; README badge added. Not yet independently audited — actual GitHub Actions run only verifiable once pushed to GitHub, which is outside this session's access; local build/test and YAML-syntax checks both pass. |
