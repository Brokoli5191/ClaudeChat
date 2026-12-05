# ClaudeChat

Paper plugin (Minecraft 26.3, Java 25) that puts Claude into the server chat as a grumpy player.

## Source of truth
- `docs/SPEC.md` is the full specification (German). Read it completely before writing code.
- Decisions in the spec are final. Do not redesign, rename, or "improve" them. Items marked **[prüfen]** must be checked against the Paper Javadoc before use.
- `src/main/resources/persona.md`, `refusals.txt`, `redirects.txt` are supplied content. Ship them verbatim, never edit them.

## Environment (Claude Code cloud)
- JDK 25 at `/usr/lib/jvm/java-25-openjdk-amd64` (`JAVA_HOME`), Gradle 9.9.3 on PATH. Ignore the preinstalled JDK 21.
- First step of phase 1: `gradle wrapper --gradle-version 9.9.3`, commit the wrapper, then use `./gradlew` only.
- Network is allowlisted. If a download fails with "host not allowed", stop and report the host. No mirrors, no workarounds.
- Never set or use `ANTHROPIC_API_KEY` here. Test the API client against a local `com.sun.net.httpserver` mock via `api.base-url`.

## Commands
- Build + tests: `./gradlew build`
- Smoke test: `./gradlew runServer` in the background (`run/eula.txt` with `eula=true`), watch the log for `Done (` and for stack traces mentioning `brokoli5191`, then stop the server. Max 4 minutes.

## Workflow
- Work through the phases in `docs/SPEC.md` section 14 in order. One commit per phase (English, Conventional Commits) on the session branch. Never push to `main`.
- A phase is done when `./gradlew build` is green and its automated acceptance passes. Client-only checks go into `docs/TESTPLAN.md` as a checklist.
- Code, comments, logs: English. Player-facing messages: German, configurable.
- No MockBukkit. Keep Bukkit behind small interfaces so logic classes are unit-testable.
- Never create or modify anything under `.github/workflows/`. The release workflow is supplied and the session may lack permission to push workflow changes.

## Release (only after phase 9 passed review)
- The cloud GitHub proxy rejects tag pushes and `gh pr`/`gh release` subcommands that use GraphQL. Use the REST API via `gh api` only.
- Push the session branch, then create a **pre-release** `v0.1.0` that points at its HEAD:
  `gh api repos/OWNER/REPO/releases -f tag_name=v0.1.0 -f target_commitish=BRANCH -f name="ClaudeChat v0.1.0" -F prerelease=true -f body="..."`
  Take OWNER/REPO from the path of `git remote get-url origin`. Don't use `{owner}/{repo}` placeholders or `gh repo view`.
- The release body lists what was built and states that the in-game checks in `docs/TESTPLAN.md` are still open.
- `.github/workflows/release.yml` then builds the jar on GitHub Actions and attaches it. Poll `gh api repos/OWNER/REPO/releases/tags/v0.1.0` until the asset `ClaudeChat-0.1.0.jar` appears (max 10 minutes). If the workflow fails, read the run via `gh api repos/OWNER/REPO/actions/runs` and report.
- If creating the release returns 403, stop and report. The user will click "Draft a new release" on GitHub instead. The workflow runs either way.
