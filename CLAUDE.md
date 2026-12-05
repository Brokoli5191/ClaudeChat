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
- Work through the phases in `docs/SPEC.md` section 14 in order. One commit per phase (English, Conventional Commits) on the session branch. Push to `main` only in the release step below.
- A phase is done when `./gradlew build` is green and its automated acceptance passes. Client-only checks go into `docs/TESTPLAN.md` as a checklist.
- Code, comments, logs: English. Player-facing messages: German, configurable.
- No MockBukkit. Keep Bukkit behind small interfaces so logic classes are unit-testable.
- `.github/workflows/release.yml` builds and publishes releases (see Release). Change it only when the release process itself changes.

## Release (only after the current phase passed review)
- Releases come from `.github/workflows/release.yml`, which runs on every push to `main` and on manual `workflow_dispatch`. Don't create releases via `gh api .../releases`: this cloud session gets a 403 for that.
- The cloud GitHub proxy rejects tag pushes and `gh pr`/`gh release` subcommands that use GraphQL. Use the REST API via `gh api` only. Take OWNER/REPO from the path of `git remote get-url origin`. Don't use `{owner}/{repo}` placeholders or `gh repo view`.
- To release: set `version=X.Y.Z` (no `-SNAPSHOT`) in `gradle.properties`, commit it on the session branch, push the session branch, then `git push origin HEAD:main`.
- What the workflow does: it reads the `version=` line from `gradle.properties`. A `SNAPSHOT` version ends the job successfully without a release. Otherwise it runs `./gradlew build -Pversion=$VERSION`. If release `vX.Y.Z` already exists, the job ends without error. Otherwise it creates the pre-release `vX.Y.Z` with `build/libs/ClaudeChat-X.Y.Z.jar`, generated release notes, and the pushed commit as target.
- Watch the run with `gh api "repos/OWNER/REPO/actions/runs?branch=main"`, then poll `gh api repos/OWNER/REPO/releases/tags/vX.Y.Z` until the asset `ClaudeChat-X.Y.Z.jar` appears (max 10 minutes). If the run fails, read it via `gh api repos/OWNER/REPO/actions/runs/RUN_ID/jobs` and `gh api repos/OWNER/REPO/actions/jobs/JOB_ID/logs`, fix the cause, and push again.
- The in-game checks in `docs/TESTPLAN.md` stay open until someone runs them on a real server with a real key.
