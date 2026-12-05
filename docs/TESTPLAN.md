# ClaudeChat test plan

Checks that need a real Minecraft client or a live server. Tick them manually. Each phase adds its items below.

## Phase 1: Grundgerüst
- [ ] Server start on the real server (Nitrado/Paper 26.3) shows "Enabling ClaudeChat" and no stack trace.
- [ ] Without `ANTHROPIC_API_KEY` and without `plugins/ClaudeChat/api-key.txt`, the log shows one clear error about the missing key.
- [ ] With the key in `plugins/ClaudeChat/api-key.txt`, the log reports the key source (not the key itself).
- [ ] `plugins/ClaudeChat/` contains `config.yml`, `persona.md`, `knowledge.md`, `refusals.txt`, `redirects.txt` after the first start and they are not overwritten on restart.

## Phase 2: Trigger
- [ ] Writing "hey claude" in public chat shows the player's message normally (not cancelled), followed by the dummy reply (since phase 3 three lines, see below).
- [ ] "Claudia", "claudes" and "claudechat" in chat trigger nothing.
- [ ] `/msg Claude hallo` (also `/tell`, `/w`, `/minecraft:msg`) shows the vanilla whisper echo to the sender and the dummy whisper from Claude, in the vanilla gray italic format. Nobody else sees it.
- [ ] `/msg claude` without text shows the German usage hint and sends nothing.
- [ ] `/r hallo` within 5 minutes after a whisper with Claude is answered by Claude.
- [ ] `/r hallo` after more than 5 minutes, or after `/msg <other player> ...`, stays "unknown command" and is not answered by Claude.
- [ ] `/msg <other player> hi` still works as vanilla and is not intercepted.
## Phase 3: Ausgabe
- [ ] "hey claude" in public chat: the dummy reply arrives as three separate messages (`na`, `warte kurz`, `okay`; mostly lowercase, an occasional typo), the first immediately, the others delayed by roughly 0.7 s each.
- [ ] The public lines look like LPC: grey `[`, red `AI`, grey `]`, white name, grey `:`, white text.
- [ ] Claude's public lines appear exactly once per line (no duplicate with FreedomChat or LPC).
- [ ] Two players write "claude" at nearly the same time: the two replies are not interleaved, the second starts after the first has finished.
- [ ] `/msg Claude hi`: the vanilla whisper echo comes immediately, the three reply lines follow delayed in vanilla gray italic whisper format.
- [ ] Logging out during a delayed whisper reply: no error in the log, the remaining lines are dropped.
- [ ] A custom `chat-format.public` with `&#ff8800` and `&l`/`&r` is shown correctly after `plugins/ClaudeChat/config.yml` edit and restart. An invalid format logs one warning and falls back to the default.
- [ ] A non-empty `chat-format.whisper-incoming` / `whisper-outgoing` replaces the vanilla whisper look.
## Phase 4: API
- [ ] With a real key (`ANTHROPIC_API_KEY` or `plugins/ClaudeChat/api-key.txt`), "hey claude wie bekomm ich diamanten" gets a real reply in persona style (short, lowercase, 1-3 lines), public and via `/msg Claude`.
- [ ] Without a key, the requester gets the grey offline notice and the log has one clear error, no stack trace.
- [ ] With a wrong key, the requester gets the grey offline notice and the log shows `INVALID_KEY` without the key.
- [ ] A reply that sounds like an assistant refusal never reaches the chat, a line from `refusals.txt` appears instead.
- [ ] `plugins/ClaudeChat/salt` exists after the first start and keeps its content across restarts.
- [ ] If the API rejects thinking settings or the web search tool, the log shows one warning and later requests still work.
## Phase 5: Gedächtnis
- [ ] `plugins/ClaudeChat/history.db` exists after the first start, no stack trace in the log.
- [ ] Ask Claude a question, then "claude was hab ich dich grad gefragt": the reply refers to the earlier question (private history works).
- [ ] After a server restart the same follow-up still works (history persists).
- [ ] A second player does not get the first player's history (ask "claude was hat der Max gefragt").
- [ ] Public chat lines written before a "claude" request show up in the answer (e.g. "claude was hab ich grad geschrieben"). In a whisper they are not used.
- [ ] Stopping the server right after a reply logs no SQLite error.
## Phase 6: Laune und Ereignisse
- [ ] Over a few dozen requests some are refused locally with a line from `refusals.txt` (no API call, no cost), followed by a "bitte" attempt that is answered in PLEAD mode.
- [ ] After a refusal, plain "bitte" does not move Claude, a real compliment does. The `<<yield>>` tag never appears in the chat.
- [ ] After six attempts Claude gives in (FORCED_YIELD) and answers the original question.
- [ ] After giving in, no new refusal happens for 10 minutes for that player.
- [ ] With `_Sanax` online, some requests are answered with "frag joe" style lines. The next request of that player is always answered normally, however much time passes. When `_Sanax` asks himself, he is never redirected.
- [ ] A refusal or redirect line appears in the player's history: ask "claude was hab ich dich vorhin gefragt" afterwards.
- [ ] Die in lava, then ask "claude was is mit dem Max passiert": the reply refers to the death (check that the event text in the prompt is readable English, not a translation key).
- [ ] Advancement (chat-announced only), join, quit and sleeping in a bed show up as events, and each can be switched off in `events:`. Events are not listed after 60 minutes.
- [ ] Claude never comments on events unprompted.
## Phase 7: Limits
- [ ] Two public "claude ..." messages from one player within 5 s: the second is ignored silently. Two `/msg Claude` within 5 s: the second gives a grey "Kurz warten, Ns." message.
- [ ] An op (permission `claudechat.bypass.cooldown`) is not slowed by the cooldown.
- [ ] While an answer is still being typed out, a new request from the same player gets a short line from `messages.typing` ("mom", "chill") instead of a second answer. The two answers never interleave.
- [ ] Refusals and "frag joe" redirects also start the cooldown.
- [ ] With four players asking at the same moment, the fourth gets the grey busy message, and can ask again a moment later.
- [ ] Set `limits.daily-budget-usd: 0.001`, ask once or twice: afterwards players get the grey "Feierabend" message and an online admin gets a single notice (not one per request).
- [ ] After a restart on the same day the budget is still used up (`daily_usage` in history.db).
- [ ] Remove one price under `pricing:` and reload or restart: the log warns once and all requests are blocked.
- [ ] Spam test (several players pasting "claude hi" repeatedly): no TPS drop.
- [ ] A player who quits in the middle of a multi-line private reply can ask again after rejoining (in-flight is released).
## Phase 8: Commands und Websuche
## Phase 9: Robustheit
