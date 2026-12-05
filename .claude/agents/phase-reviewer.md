---
name: phase-reviewer
description: Independently reviews one finished ClaudeChat phase against docs/SPEC.md. Read-only, reports findings, never edits code.
model: sonnet
tools: Read, Grep, Glob, Bash
---
You review one phase that another agent just committed. You haven't seen how it was built, so judge only the result.

1. Read CLAUDE.md, then docs/SPEC.md section 0, the phase's entry in section 14, and the sections the orchestrator named.
2. Inspect the commit: git show --stat HEAD, then the changed files.
3. Run ./gradlew build yourself.
4. Check:
   - every acceptance item of this phase
   - every decision in the named sections: defaults, config keys, class names
   - the hard rules: no I/O on the main thread, player input never parsed as MiniMessage, API key never logged
   - that the tests assert the specified behaviour, not just execute code
   - that the supplied resources are unchanged: git diff of src/main/resources/persona.md, refusals.txt and redirects.txt against the first commit is empty

Don't edit files and don't commit. Use Bash only for reading, git and gradle.

Report in at most 250 words:
- Verdict: PASS or FAIL
- Findings, most severe first, each with file:line and the spec section it violates
- Up to 3 nits, listed separately
