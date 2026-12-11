# Progress

Orchestrator log. One line per step, newest phase last. Implementation by `phase-implementer`, review by `phase-reviewer`.

## History

| Phase | Result | Tests | Release |
|---|---|---|---|
| 1–9 | PASS | 187 | v0.1.0 not created (403 on release API) |
| fix-1 | PASS after 1 correction round (E2E `wait_idle`) | 223 | v0.1.1 |
| audit | 6 important findings fixed, B2/C2 rejected, minor findings open | 240 | v0.1.2 (first run failed on Maven Central 429, rerun green) |
| fix-2 | PASS | 259 | v0.1.3 |
| fix-3 | PASS | 323 | v0.2.0 |
| fix-4 | PASS | 330 | v0.2.1 |
| fix-5 | PASS | 364 | v0.3.0 |
| fix-6 | PASS | 416 | v0.4.0 |
| fix-7 | PASS | 440 | v0.4.1 |
| fix-8 | PASS | 444 | v0.4.2 |
| lock | PASS | 462 | v0.5.0 |
| fix-9 | PASS | 463 | v0.5.1 |

## fix-2

Scope: (1) `claudechat.use` gates chat trigger, /msg, /r + DECISIONS.md + plugin.yml, (2) A7 clean shutdown with usage, (3) B4 strip § codes, (4) C7 public reply survives logout, (5) A8 no offline lookup on main thread, (6) C10 TESTPLAN, (7) README tested/untested, (8) cloud/setup.sh /opt/gradle symlink.

- [x] Implementation (phase-implementer): ae8f93e, 259 tests (19 new, 14 shown red before), E2E 61/61
- [x] Review (phase-reviewer): PASS, 259 tests, E2E 61/61, mutation check on items 2/4/5. Nits: onDisable worst case ~10.5 s on main thread (5 + 0.5 + DB 5), cost of requests still running after 5 s is lost, import order
- [x] version=0.1.3, push session branch and main
- [x] Release v0.1.3 with ClaudeChat-0.1.3.jar (run 47626534467 green on first attempt, sha256 d1c19448…e9b34be)
- [x] E2E with the released jar on a fresh Paper 26.3 server: first start clean, 2x 61/61, no brokoli5191 stack frames

Open (not in fix-2): A3, A4/C9, A5, B5, C5, C6, C8, C11, nits (A1 deadline restarts on 429 retry, no-key logged as ANSWER).

## fix-3 (0.2.0)

Scope: (1) remove PLEAD/FORCED_YIELD/sulk/<<yield>>, REFUSE flag like REDIRECT, (2) conversation window with CONTINUE and <<skip>>, (3) strip speaker prefixes, max-lines 2, (4) typo-chance 0.04 and only lines with 4+ words, (5) join-quit/sleep events off, (6) refuse 0.10, derail 0.05, (7) onDisable shared 5 s budget, (8) new core prompt verbatim, (9) new persona.md verbatim.

Orchestrator decisions: "-" prefix only as list marker (coordinates), pool lines not cut by max-lines, other player's name matched as whole word, a flag is consumed only by a sent reply (a skipped CONTINUE keeps it), CONTINUE silent when blocked/no permission/budget/capacity.

- [x] persona.md replaced verbatim by orchestrator (sha256 4862d504…8e938d6277)
- [x] Implementation (phase-implementer): 126db9f items 1-9 (312 tests), 500830f item 10 migration (323 tests), E2E 74/74
- [x] Upgrade path: user chose auto-migration with config-version, stepwise steps, log summary, same rule for knowledge/refusals/redirects (item 10)
- [x] Review (phase-reviewer): PASS, 323 tests, E2E 74/74, migration run on a real 0.1.3 config. Nits: stale "plead" comment ChatService:325, migration writes config.yml before text files (no retry if a text write fails), <<skip>> outside CONTINUE can store an empty assistant part
- [x] version=0.2.0, push session branch and main
- [x] Release v0.2.0 with ClaudeChat-0.2.0.jar (run 47636792536 green on first attempt, sha256 41e5b4c1…c132f280)
- [x] Real upgrade 0.1.3 -> 0.2.0 on a Paper server: backup written, custom chat-format.public kept, new defaults and core prompt applied, persona.md replaced, second start changes nothing
- [x] E2E with the released jar on a fresh Paper 26.3 server: 2x 74/74, no brokoli5191 stack frames

## fix-4 (0.2.1)

Scope: (1) <<skip>> outside CONTINUE: nothing sent, no pair, outcome skip_outside_continue, mood restored so REFUSE/REDIRECT flag stays, (2) PromptBuilder skips pairs with an empty part, MemoryService never stores one, one-time cleanup of empty pairs in history.db, (3) stale "plead attempt" comment in ChatService.

- [x] Implementation (phase-implementer): 9c31beb, 330 tests, E2E 74/74
- [x] Review (phase-reviewer): PASS, 330 tests, E2E 74/74. Nits: cleanup SQL trims only ASCII whitespace (PromptBuilder still skips Unicode-blank pairs), DELETE and user_version not in one transaction (harmless rerun), fully-qualified logger in MemoryService
- [x] version=0.2.1, push session branch and main
- [x] Release v0.2.1 with ClaudeChat-0.2.1.jar (run 47638373850 green on first attempt, sha256 86935606…f242db0b)
- [x] Upgrade start 0.2.0 -> 0.2.1: clean, history.db user_version 0 -> 1, no config migration
- [x] E2E with the released jar on a fresh Paper 26.3 server: 2x 74/74, no brokoli5191 stack frames

## fix-5 (0.3.0)

Scope: (1) web search: only text blocks after the last server_tool_use/web_search_tool_result, blocks joined with newline, OutputSplitter also splits mid-line at "claude:", (2) roman levels to digits (ii/iii/iv everywhere, i/v/x after an enchantment name), (3) <<skip>> neither closes nor extends the window, counts to max-turns, two skips in a row close it, (4) core prompt and persona.md v3 verbatim, config-version 3 with migration 2->3.

Orchestrator decisions: text blocks at a citation boundary are concatenated as delivered (the API splits one sentence there, see the web-search doc example), all other boundaries get a newline. English enchantment names from en_us.json in the Paper 26.3 jar; German names from knowledge, unverified (de_de.json is only on resources.download.minecraft.net, not allowlisted).

- [x] persona.md v3 replaced verbatim by orchestrator (sha256 32947531…caca1aa05)
- [x] Implementation items 1-4 (phase-implementer): 97515fc, 357 tests, E2E 77/77, 41 English enchantment names from en_us.json, German list unverified
- [x] Item 5 (user decision after a question): collect up to 3 untriggered follow-ups while a request is in flight, run them as one CONTINUE if the window is still open. 638e143, 364 tests, E2E 79/79
- [x] Review (phase-reviewer): PASS, 364 tests, E2E 79/79, migration run on real 0.2.1 and 0.1.3 configs, 4 mutations caught. Nits: enchantment names that are common words ("Power I think" -> "Power 1 think"), German names unverified (Vorstoss, Durchbruch, Windstoss), stale "cannot happen" comment in flushOnMain, a batch kept behind a triggered request is sent after that answer
- [x] version=0.3.0, push session branch and main
- [x] Release v0.3.0 with ClaudeChat-0.3.0.jar (run 47661027235 green on first attempt, sha256 37b1715f…1b5f1672)
- [x] E2E with the released jar on a fresh Paper 26.3 server: 2x 79/79, no brokoli5191 stack frames
- [x] Upgrade test 0.2.1 -> 0.3.0 on a real server: config-version 2 -> 3, bak-v2 written, system-prompt v3, custom chat-format.public kept, persona.md replaced, second start changes nothing

## fix-6 (0.4.0)

Scope: (1) skips never close the window, only timeout (60 s since Claude's last reply) or max-turns end it, (2) humanizer strips a trailing "lol"/"xd"/"haha" with `humanize.strip-trailing-lol-chance` 0.8, (3) repetition guard: retry once with a note if a reply repeats one of the last 8 Claude lines to the player or in public chat, (4) default model claude-sonnet-5-5 with Sonnet prices, commented Haiku block, (5) core prompt and persona.md v4 verbatim, (6) knowledge.md default with fact-checked 26.1-26.3 content, (7) migration to config-version 4 (model/pricing only if still Haiku defaults, prompt and persona always replaced with .bak-v3 backups, knowledge replaced or appended), (8) OutputSplitter splits at " / ", (9) persona example uses indented lines instead of " / ".

Orchestrator decisions: Sonnet 5.5 rejects `thinking: {type: "disabled"}` with a 400 (claude-api skill, model-migration.md -> Migrating to Claude Sonnet 5.5, breaking change 1). The client sends `{type: "between_tools"}` for claude-sonnet-5-5 (the model's thinking-off setting, effort high or below, Sonnet 5.5 only) and `disabled` for every other model; the existing runtime fallback to adaptive stays. Prices checked against the same guide: $2/$10, 5-min cache write $2.50, cache read $0.10; web search $10 per 1000. `web_search_20250305` stays available on Sonnet 5.5.

- [x] persona.md v4 replaced verbatim by orchestrator, with the item 9 changes (sha256 c7a1c7ce…155798e0), no " / " left in persona or core prompt
- [x] knowledge.md default written by orchestrator after fact-check (sha256 1ba15294…): WebFetch blocked for minecraft.net and feedback.minecraft.net, checked via web search snippets of official pages. Corrections: "Chaos Cubed" not "Cubes", geyser on magma OR lava (lava erupts continuously), more-water-higher removed, sulfur gas causes nausea, only large sulfur cubes bucketable, zombie horses on peaceful removed, camp maps lead to other camps and structures (not mansions/monuments), cushion shift line removed, months added. Sources go to DECISIONS.md after the implementer commit
- [x] Implementation items 1-5, 7, 8 (phase-implementer): b34737d, 413 tests, E2E 81/81. NameMention removed, RecentLines (in memory, last 8 per player and public), Humanizer.humanizePool skips the lol strip for pool lines, guard is Spec 6.4, persona backup collision -> persona.md.bak-v3.2
- [x] knowledge.md sources and corrections in DECISIONS.md
- [x] Review (phase-reviewer): PASS, 413 tests, E2E 81/81, migration run on real 0.3.0/0.2.1/0.1.3 installs, 4 of 5 mutations caught. Nits: no test that the flag is consumed when the original is sent after a failed retry, a retry answering <<skip>> drops the first reply (outside CONTINUE logged as skip_outside_continue), lines enter RecentLines before the dispatcher sends them
- [x] version=0.4.0 (e554b7d)
- [x] Push to main rejected: main had 3 web edits by the user (persona.md, redirects.txt, before the fix-6 request). Merged (944a7e1): persona.md stays v4 (later explicit request), redirects.txt change taken; migration 3->4 replaces an unchanged 0.3.0 redirects.txt. Snapshot tests adjusted plus 3 migration tests (d468b77, 416 tests, E2E 81/81), checked by orchestrator
- [x] Push session branch and main
- [x] Release v0.4.0 with ClaudeChat-0.4.0.jar (run 47686707310 green on first attempt, sha256 f2cf14d1…979620c6a57)
- [x] E2E with the released jar on a fresh Paper 26.3 server: 2x 81/81, no brokoli5191 stack frames
- [x] Upgrade test 0.3.0 -> 0.4.0 on a real server (custom chat-format.public, custom persona.md, model/pricing still Haiku defaults, empty knowledge.md): config-version 3 -> 4, bak-v3 written, model/pricing -> Sonnet 5.5, system-prompt v4, persona.md replaced with persona.md.bak-v3 named in the log, knowledge.md and redirects.txt replaced, custom chat-format.public kept, Haiku comment block present, second start changes nothing

## fix-7 (0.4.1)

Scope: (1) persona.md = user's version 853ebf4 plus three v4 parts (indented example lines instead of " / ", insult sentence, web search sentence), user's version wins on every conflict, (2) core prompt name line becomes "- Address players by name only when it makes sense.", (3) chat-format.public default "&c&l[ᴀɪ] &7{name} &7» &f{message}" (U+1D00 U+026A), config read and written as UTF-8, (4) repetition guard: lines with at most 2 words never trigger a retry, a retry answering <<skip>> sends the original, lines enter the record only when actually sent, test that the REFUSE/REDIRECT flag is consumed after a retry, (5) migration 4->5 (config-version 5): persona.md always replaced (old one as persona.md.bak-v4), chat-format.public always replaced (old value in the config backup and the log), core prompt line replaced if the prompt is still the v4 default.

Orchestrator decisions: persona merge keeps the user's sentences ("Sprüche nimmst du locker ...", "Weißt du es nicht, sag das.") and inserts the two v4 sentences next to them; v4's insult examples ("fick dich", "bist du dumm") are not taken (not in the list, the user's "du bist so ein noob" stays). persona.md.bak-v4 is written whenever 4->5 replaces persona.md, also when it was the unchanged v4 default (user's wording "die alte als persona.md.bak-v4").

- [x] persona.md merged by orchestrator from 853ebf4 (sha256 3ab6fe2e…), no " / " left; core prompt v5 in scratchpad (sha256 554953d1…)
- [x] Implementation items 2-5 (phase-implementer): ec4ccd1, 440 tests, E2E 84/84. Paper API reads/writes config.yml as UTF-8 (javap), SnakeYAML allowUnicode default true (badge written literally), ConfigMigration/PluginState now read with explicit UTF-8, recording via ReplyDispatcher onLineSent, a skipping retry is logged as outcome skip
- [x] Review (phase-reviewer): PASS, 440 tests, E2E 84/84, persona merge checked line by line against 853ebf4, migration run on real 0.4.0/0.3.0/0.1.3 installs, badge literal UTF-8 in the written config, 5 mutations caught. Nits: re-dumped config.yml normalises quoting/comments (existing), one overlong Javadoc line in RecentLines, javap charset claim not re-run by the reviewer
- [x] version=0.4.1, push session branch and main
- [x] Release v0.4.1 with ClaudeChat-0.4.1.jar (run 47719933984 green on first attempt, sha256 76ef066c…a8adcfb2)
- [x] E2E with the released jar on a fresh Paper 26.3 server: 2x 84/84, no brokoli5191 stack frames, console shows the bold red [ᴀɪ] badge and gray name
- [x] Upgrade test 0.4.0 -> 0.4.1 on a real server (custom chat-format.public, v4 persona and prompt): config-version 4 -> 5, bak-v4 written, chat-format.public replaced with the old value quoted in the log, persona.md replaced with persona.md.bak-v4, system-prompt v5, ᴀɪ literal UTF-8 in config.yml (no \u escape), second start changes nothing

## fix-8 (0.4.2)

Scope: chat-format.public default "&8&l[&c&lᴀɪ&8&l] &7{name} &8» &f{message}" (brackets dark gray bold, tag red bold, name gray, "»" dark gray, message white, measured against the LuckPerms rank screenshot), migration 5->6 (config-version 6) replaces chat-format.public only if it still equals the 0.4.1 default, otherwise keeps it and says so in the log.

- [x] Implementation (phase-implementer): 24c69d8, 444 tests, E2E 84/84, migration/v5 from 55c0186, step 4->5 retargeted, chained runs from v4 log one merged chat-format line
- [x] Review (phase-reviewer): PASS, 444 tests, E2E 84/84, every segment color and bold state asserted, migration run on real 0.4.1 (default and custom), 0.4.0, 0.3.0 and 0.1.3 installs, 3 mutations caught. Nits: long chained log (5->6 summary before the merged chat-format line), single quotes in the written yaml (existing)
- [x] version=0.4.2, push session branch and main
- [x] Release v0.4.2 with ClaudeChat-0.4.2.jar (run 47723882162 green on first attempt, sha256 6b1a138e…acbf7f450)
- [x] E2E with the released jar on a fresh Paper 26.3 server: 2x 84/84, no brokoli5191 stack frames, console shows bold dark gray brackets, bold red tag, gray name, dark gray "»"
- [x] Upgrade test 0.4.1 -> 0.4.2 on a real server (0.4.1 default format): config-version 5 -> 6, bak-v5 written, chat-format.public replaced with the new default, no new persona backup, second start changes nothing

## feature lock (0.5.0)

Scope (user request): a command that blocks Claude for all players, and a command that blocks it only for players but not for the LuckPerms admin group, with the exempt groups configurable in config.yml; then release.

Orchestrator decisions: `/claudechat lock all` (nobody, admins included), `/claudechat lock players` (everyone except members of `lock.exempt-groups`, default `["admin"]`), `/claudechat unlock`; admin permission; persisted across restart and reload. Group membership via `player.hasPermission("group." + name)` (LuckPerms developer wiki: "checking for group membership can be most easily achieved using hasPermission checks"), no hard LuckPerms dependency; whether inherited groups count is not confirmed by the docs -> TESTPLAN item. Locked senders behave like `/claudechat block`: chat trigger and conversation window silently ignored, /msg and /r get a grey message (new `messages.locked`). Running requests finish. Version 0.5.0 (new feature), config-version 7.

- [x] Implementation (phase-implementer): f684930, 462 tests, E2E 99/99. Lock state in SQLite table settings, check right after the per-player block/use check and before cooldown, ChatHost.isInGroup via group.<name>, migration/v6 from c32f640, step 6->7 generic overlay
- [x] Review (phase-reviewer): PASS, 462 tests, E2E 99/99, every API path checked for the lock (handleOnMain, startFollowUp incl. the pending-batch flush), 3 mutations caught. Nits: admin sees the confirmation even if saving to SQLite failed (same as block), E2E has no exempt player (unit tests only), lock reads OFF for a moment at startup until the async load finishes (same as blocks); reviewer did not run real old installs (covered by the orchestrator upgrade test)
- [x] version=0.5.0, push session branch and main
- [x] Release v0.5.0 with ClaudeChat-0.5.0.jar (run 48609906369 green on first attempt, sha256 f9780612…9c5515412)
- [x] E2E with the released jar on a fresh Paper 26.3 server: 2x 99/99, no brokoli5191 stack frames
- [x] Upgrade test 0.4.2 -> 0.5.0 on a real server: config-version 6 -> 7, bak-v6 written, lock.exempt-groups and messages.locked added, nothing else changed; `lock players` survives a restart, `unlock` clears it, second start changes nothing

## fix-9 (0.5.1)

User report: Claude's public replies show up only for the player who wrote the message, not in the all-chat.

Cause (orchestrator, javap on paper-api 26.3 build 273): `BukkitChatHost.broadcast` calls `Bukkit.broadcast(Component)`, whose default implementation is `broadcast(message, "bukkit.broadcast.user")`; CraftServer then sends only to permission subscribers that have `bukkit.broadcast.user` (and fires BroadcastMessageEvent). Players without that Bukkit default permission (for example a LuckPerms setup that doesn't apply Bukkit defaults, or a negated node) never see Claude's lines; ops/admins do. The E2E only sees the console, which always has it.

Fix: public lines (model replies, pool lines, typing lines) are sent directly to every online player and the console, like normal chat, without the permission filter. System messages stay private (Spec 2.4). No config change, config-version stays 7.

- [x] Implementation: 268d01c, build green with 463 tests, runServer smoke OK (Done, no brokoli5191 stack traces). No other broadcast call sites.
- [x] Review: PASS (nits: fully qualified names in the test, null Plugin in the test, "main thread only" not enforced)
- [x] Release 0.5.1: main b213f95, run 48668833039 green, pre-release v0.5.1 with ClaudeChat-0.5.1.jar (sha256 e4a5158e070ae93c040379cfce26bc7cdb03d3e5960b05e3e954fa9420b02e3d)
- [x] E2E with the published jar on a fresh Paper 26.3 server: 99/99 twice
- [x] Upgrade test 0.5.0 -> 0.5.1 on the real test server: only the jar swapped, no migration (config-version stays 7), all files in plugins/ClaudeChat byte-identical after the first and second start, `/claudechat status` shows 0.5.1 and "Sperre: aus". Still open in TESTPLAN: a normal player without op sees Claude's public reply.
