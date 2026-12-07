# Cat Disk agent instructions

Read [TODO.md](TODO.md) for the planned product scope. Cat Disk targets macOS, Windows, and Android.

## Agent workflow

- Make repository changes on the `dev-agent` branch. Switch to it before editing, creating it if needed.
- After each completed change, run the relevant checks and commit that change on `dev-agent`.
- When `dev-agent` accumulates a substantial batch of commits, open a pull request against the default branch.
  Use judgment for the batch size. Reuse an existing open pull request for `dev-agent` and push the branch
  as needed to create or update it. Require explicit approval for a direct push to the default branch or
  for merging a pull request.
- After opening or updating a pull request, self-review the whole branch relative to its base using the
  repository's review rules. Report findings and propose concrete fixes. Keep the review itself read-only.

## README

- Before editing `README.md`, read it in full if it exists and verify its claims against the current project.
- Keep the README to a short introduction, brief C1/C3-level component descriptions, and a feature list.
  Use at most one sentence per component or feature. Up to four sentences are enough for the introduction.

## Release builds

- After committing a change that affects application behavior or packaging, build a fresh release for each
  affected platform using the project's Gradle tasks. Build a release APK for Android and self-contained
  installer packages with a bundled Java runtime for macOS and Windows.
- Smoke-test each release on its target platform by installing and launching it, checking its main workflow
  and the changed behavior. Report any platform or check that remains unverified.
- After a successful Android release smoke test, send the APK and smoke-test screenshots to the project owner
  in a private Telegram message. Use a short kebab-case APK filename that describes the change.
