# ClaudeChat test plan

Checks that need a real Minecraft client or a live server. Tick them manually. Each phase adds its items below.

## Phase 1: Grundgerüst
- [ ] Server start on the real server (Nitrado/Paper 26.3) shows "Enabling ClaudeChat" and no stack trace.
- [ ] Without `ANTHROPIC_API_KEY` and without `plugins/ClaudeChat/api-key.txt`, the log shows one clear error about the missing key.
- [ ] With the key in `plugins/ClaudeChat/api-key.txt`, the log reports the key source (not the key itself).
- [ ] `plugins/ClaudeChat/` contains `config.yml`, `persona.md`, `knowledge.md`, `refusals.txt`, `redirects.txt` after the first start and they are not overwritten on restart.

## Phase 2: Trigger
- [ ] Writing "hey claude" in public chat shows the player's message normally (not cancelled), followed by Claude's reply in the public LPC format.
- [ ] "Claudia", "claudes" and "claudechat" in chat trigger nothing.
- [ ] `/msg Claude hallo` (also `/tell`, `/w`, `/minecraft:msg`) shows the vanilla whisper echo to the sender and Claude's whisper reply, in the vanilla gray italic format. Nobody else sees it.
- [ ] `/msg claude` without text shows the German usage hint and sends nothing.
- [ ] `/r hallo` within 5 minutes after a whisper with Claude is answered by Claude.
- [ ] `/r hallo` after more than 5 minutes, or after `/msg <other player> ...`, stays "unknown command" and is not answered by Claude.
- [ ] `/msg <other player> hi` still works as vanilla and is not intercepted.

## Phase 3: Ausgabe
- [ ] "hey claude" in public chat: a reply of several lines (ask something that gets 2-3 lines) arrives as separate messages, the first immediately, each further one delayed by a typing delay of roughly 0.5 to 2.5 s depending on its length; mostly lowercase, an occasional typo.
- [ ] The public lines look like LPC: grey `[`, red `AI`, grey `]`, white name, grey `:`, white text.
- [ ] Claude's public lines appear exactly once per line (no duplicate with FreedomChat or LPC).
- [ ] Two players write "claude" at nearly the same time: the two replies are not interleaved, the second starts after the first has finished.
- [ ] `/msg Claude hi`: the vanilla whisper echo comes immediately, the reply lines follow delayed, one message per line, in vanilla gray italic whisper format.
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
- [ ] Over a few dozen requests some are refused locally with a line from `refusals.txt` (no API call, no cost). The next request of that player is always answered normally, however much time passes (no begging needed).
- [ ] After a refusal, no new refusal happens for that player for 10 minutes after the last one.
- [ ] A multi-part refusal such as "bin afk | eig nd | aber für dich schon" arrives with all three parts, in order (they are not cut to `output.max-lines`).
- [ ] With `_Sanax` online, some requests are answered with "frag joe" style lines. The next request of that player is always answered normally, however much time passes. When `_Sanax` asks himself, he is never redirected.
- [ ] A refusal or redirect line appears in the player's history: ask "claude was hab ich dich vorhin gefragt" afterwards.
- [ ] Die in lava, then ask "claude was is mit dem Max passiert": the reply refers to the death (check that the event text in the prompt is readable English, not a translation key).
- [ ] Advancement (chat-announced only), join, quit and sleeping in a bed show up as events, and each can be switched off in `events:`. Events are not listed after 60 minutes. (`events.join-quit` and `events.sleep` are off by default since 0.2.0, switch them on in `config.yml` to test.)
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
- [ ] `/claudechat status` (as a normal player) shows version, key source, model, web search state, last API error and the budget of today.
- [ ] `/claudechat reset` deletes your own history: ask something, `/claudechat reset`, then "claude was hab ich dich gefragt" has no memory. A pending refuse or "frag joe" flag and an open conversation window are gone too.
- [ ] `/claudechat usage` shows your requests and tokens for today and in total. `/claudechat usage all` is refused for non-ops and shows cost per player (today / 30 days) for ops.
- [ ] A non-op sees only `status`, `reset` and `usage` in tab completion. Ops also see `block`, `unblock`, `mood`, `reload`, `debug`, `usage all` and `reset <player>`.
- [ ] `/claudechat block <player>` (tab completion lists online players): the blocked player writing "claude ..." in public chat gets no reaction at all, `/msg Claude hi` gets the grey "Claude spricht nicht mit dir." Both stay blocked after a server restart. `/claudechat unblock <player>` (tab completion lists blocked names) reverses it. Blocking an unknown name gives a grey "unbekannt" message.
- [ ] `/claudechat reset <player>` as op clears that player's history.
- [ ] `/claudechat mood` shows players with a pending refuse or redirect flag, a running refuse cooldown, open conversation windows with turn count and remaining seconds, the mode counts of today (including continue and its skips) and the role breaks of today.
- [ ] `/claudechat debug` shows in-flight players, semaphore use, latencies, the same flags and windows, last errors and the database size.
- [ ] `/claudechat reload` after editing `config.yml`, `persona.md`, `knowledge.md`, `refusals.txt`, `redirects.txt` or the key file applies each change without restart (for example a new refusal line shows up, a changed `chat-format.public` is used). A broken `config.yml` keeps the old settings and says so.
- [ ] Reloading several times without a key logs the missing-key error only once. Adding the key and reloading logs the key source, and removing it again logs the error once more.
- [ ] With a real key and `web-search.enabled: true`, a question about current events ("claude wer hat gestern gewonnen") may trigger a search. `/claudechat usage` shows a search count and the cost includes the search price.
- [ ] If the console does not enable web search for the key, the log shows one warning, `/claudechat status` shows "Websuche: aus (API hat das Tool abgelehnt)" and answers keep working.
- [ ] `plugins/ClaudeChat/history.db` has a `request_log` row per request (including local refusals) and rows older than `request-log-days` disappear.

## Phase 9: Robustheit

JUnit covers the logic behind each scenario (see `MemoryServiceRobustnessTest`, `AnthropicClientTest`, `ReplyDispatcherTest`, `LimitServiceTest`, `UsageServiceTest`). The items below need the real server.

- [ ] Key missing: no key file and no `ANTHROPIC_API_KEY`. Asking Claude (public and `/msg`) gives the grey offline notice, the log has one error and no stack trace, and the server keeps running.
- [ ] Key wrong: a bogus key gives the grey offline notice, the log shows `INVALID_KEY` without the key. Fix the key file and `/claudechat reload`: the next request works.
- [ ] Network gone (block outbound HTTPS on the host, or use a bad `api.base-url`): requests fail after at most the configured timeout with the grey error message (`messages.error`, "Da ist was schiefgelaufen ..."), not the offline notice (spec 7: the offline notice is only for a missing or invalid key), `/claudechat status` shows the last error, no TPS drop. After the network is back the next request works.
- [ ] Budget reached (`limits.daily-budget-usd: 0.001`): the "Feierabend" message appears, one admin notice only, and after a restart on the same day the budget is still used up.
- [ ] Restart during a running request: stop the server while a request is in flight. Shutdown completes cleanly, no SQLite error, and the unfinished question is not in the history after the restart (no half pair). The same player can ask again right away.
- [ ] Restart while lines of a reply are still scheduled: the remaining lines are not sent after the restart, no error in the log.
- [ ] Database locked: open `plugins/ClaudeChat/history.db` with an external tool that holds a write lock and ask Claude. The reply still arrives, the log shows a "Could not store history" warning, no stack trace, no server freeze. Releasing the lock restores history writes.
- [ ] `history.db` cannot be opened at startup (replace it with a garbage file or make it unreadable): the log shows one severe "Could not open history.db" message and the plugin disables itself, the server keeps running.
- [ ] Two players write "claude ..." at the same moment (public and private mixed): both get their own answer, public answers do not interleave, no answer goes to the wrong player.
- [ ] A player logs out in the middle of a multi-line private reply: the rest is dropped without an error, and after rejoining the player can ask again immediately.
- [ ] A player logs out in the middle of a multi-line public reply: the remaining lines still play out for everyone, and the next queued public reply follows.

## Fix 1: Betrieb ohne Umwege

Automatisch geprüft (kein Client nötig): `ChatServiceTest` (alle Modi, Budget, Auslastung, Cooldown, Fehler) und `tools/e2e/run_e2e.py` (siehe unten). Offen sind nur die Punkte mit echtem Client.

- [ ] Frischer Server nur mit dem Jar: Nach dem ersten Start liegt `plugins/ClaudeChat/api-key.txt` mit genau einer Kommentarzeile, das Log meldet einmal den fehlenden Key. Key unter den Kommentar schreiben, `/claudechat reload` (als Op im Spiel): Das Log meldet die Key-Quelle, die nächste Anfrage klappt ohne Neustart.
- [ ] `/claudechat reload` im Spiel: kein spürbarer Tick-Hänger, die Bestätigung kommt kurz danach. Eine kaputte `config.yml` meldet "Reload fehlgeschlagen" und die alten Einstellungen bleiben aktiv.
- [ ] `/msg Claude` ohne Text zeigt den Hinweis aus `messages.msg-usage`. Wird der Text in der `config.yml` geändert, gilt er nach `/claudechat reload`.
- [ ] Budget erreicht (`limits.daily-budget-usd: 0.001`): Der Admin-Hinweis kommt einmal und folgt `messages.budget-admin` mit `{spent}` und `{limit}`.
- [ ] Ein Spieler, dessen Anfrage wegen Budget oder Auslastung abgelehnt wurde, kann sofort erneut fragen (kein Cooldown). Nach einer angenommenen Anfrage gilt der Cooldown wie bisher.
- [ ] `/claudechat simulate ...` ist für Spieler (auch Ops) weder in der Tab-Completion sichtbar noch ausführbar. Nur die Konsole darf es.
- [ ] Eine bestehende `history.db` aus einer älteren Version startet ohne Fehler, `request_log` hat danach die Spalte `outcome` (alte Zeilen: `ok`).

### Automatische Prüfung gegen einen Mock der API

Nicht Teil von `./gradlew build` (braucht einen Minecraft-Server, auf GitHub Actions läuft sie nicht). Lokal oder in der Cloud:

```
python3 tools/e2e/run_e2e.py
```

Das Skript startet einen lokalen Mock der Anthropic-API (`tools/e2e/mock_anthropic.py`), startet `./gradlew runServer` zweimal (`api.base-url` zeigt auf den Mock, der Key ist ein Dummy in `api-key.txt`, `ANTHROPIC_API_KEY` wird nie gesetzt) und steuert das Plugin über `/claudechat simulate <name> <public|private> <text>` (nur Konsole). Geprüft werden: Dateien beim ersten Start, Moduswahl (ANSWER, REFUSE mit Folgeanfrage, DERAIL, REDIRECT mit Folgeanfrage, CONTINUE im Gesprächsfenster mit einem `<<skip>>`), der Request-Body am Mock (Modell, thinking disabled, effort low, keine Sampling-Parameter, Websuche, cache_control, user-Turn am Ende), die verzögerte mehrzeilige Ausgabe, Fehlerfälle (529, 401, Rollenausfall), `/claudechat reload` mit neuem und falschem Key und mit kaputter config, der Verlauf in `history.db` nach dem Neustart und die `outcome`-Spalte samt Migration einer alten Datenbank. Serverlogs landen in `run/e2e-boot-1.log` und `run/e2e-boot-2.log`. Aufruf und Optionen stehen im Kopf von `tools/e2e/run_e2e.py`. Dauer rund drei bis vier Minuten, Exit-Code 0 heißt alles bestanden.

Für ein veröffentlichtes Jar: `python3 tools/e2e/run_e2e.py --server-dir DIR` (frischer Paper-Ordner mit `paper.jar` und nur dem Release-Jar in `plugins/`; das Skript startet dort `java -jar paper.jar nogui`).

### Headless-Bot (mineflayer)

Nicht durchgeführt. Die aktuelle mineflayer-Version (4.39.0, Stand September 2026) kennt mit `minecraft-data` 3.119.0 Minecraft bis 26.1, nicht 26.3. Ein eigenes Protokoll wird nicht gebaut. Die Punkte unten bleiben manuell:

- [ ] Ein Spieler im Offline-Mode (oder echter Client) schreibt `claude wie bekomm ich netherite`: mehrzeilige verzögerte Antwort im LPC-Look.
- [ ] `/msg Claude hallo` und danach `/r noch was`: Echo und Antwort im Vanilla-Flüsterformat, `/r` wird von Claude beantwortet.

## Fix 3 (0.2.0): natürlicherer Claude

Automatisch geprüft: `ChatServiceTest` (Gesprächsfenster, REFUSE mit Folgeanfrage, Skip), `ConversationWindowsTest`, `OutputSplitterTest`, `HumanizerTest`, `ShutdownBudgetTest`, `PluginConfigTest` (Defaults, entfernte Schlüssel, Systemprompt gegen die Golden-Datei) und `tools/e2e/run_e2e.py`. Offen sind die Punkte mit echtem Client und echtem Key.

- [ ] Die Antworten haben kein doppeltes Präfix mehr: nie "[AI] Claude: claude: ...", nie ein Pfeil, Anführungszeichen oder "antwort:" am Zeilenanfang.
- [ ] Claude schreibt meist eine Zeile, nie mehr als zwei. Tippfehler sind selten (rund 4 % der Zeilen mit mindestens vier Wörtern), nie in kurzen Zeilen.
- [ ] Gespräch: "claude wie geht's" und danach, ohne "claude", "und bei dir?": Claude antwortet. Wenige Sekunden später noch eine Nachricht: Claude antwortet wieder. Nach 60 s ohne Nachricht ist das Fenster zu: eine Nachricht ohne "claude" bekommt keine Antwort.
- [ ] (ab 0.4.0 ersetzt, siehe Fix 6) Im Fenster schreibt der Spieler an jemand anderen ("Max komm mal"): kein automatisches Schließen mehr, das Modell entscheidet per Skip.
- [ ] Im Fenster eine Nachricht, die nicht an Claude geht ("komm dc"): Claude bleibt meistens still (Skip). Es erscheint nie ein `<<skip>>` im Chat.
- [ ] Ein `<<skip>>` in einer normalen Antwort (ANSWER/DERAIL) erscheint nie im Chat und erzeugt auch keine Systemmeldung. `/claudechat debug` zeigt `skip_outside_continue` unter den letzten Fehlern.
- [ ] Nach 8 Antworten im Fenster ist es zu. Eine neue Nachricht mit "claude" startet es wieder.
- [ ] Eine zweite Person schreibt im Fenster eines anderen Spielers ohne "claude": keine Reaktion von Claude.
- [ ] Beim Verlassen des Servers (und bei `/claudechat reset`) endet das Fenster.
- [ ] Nach einer Ablehnung ("bin afk | eig nd | aber für dich schon") wird die nächste Anfrage des Spielers beantwortet, egal ob mit oder ohne "claude" (im Fenster). Kein Betteln nötig.
- [ ] Mehrere Spieler gleichzeitig mit offenem Fenster: jeder bekommt nur Antworten auf seine eigenen Nachrichten, die öffentliche Ausgabe verschachtelt nicht.
- [ ] Server stoppen (auch während einer Anfrage): `onDisable` dauert insgesamt höchstens rund 5 Sekunden.
- [ ] Join, Quit und Schlafen tauchen nicht mehr als Ereignisse auf (Default aus).
- [ ] Update einer echten 0.1.3-Installation: Jar tauschen, Server starten. Im Log steht einmal die Zusammenfassung ("Upgraded config.yml from version 1 to 2 ..."), `config.yml.bak-v1` liegt daneben, `config.yml` hat `config-version: 2`, die neuen Defaults (`output.max-lines: 2`, `typo-chance: 0.04`, `conversation:`), und ein eigenes `chat-format.public` ist unverändert.
- [ ] Dabei: eine unveränderte alte `persona.md` ist durch die neue ersetzt. Eine selbst geänderte bleibt, im Log steht eine Warnung.
- [ ] Zweiter Start und `/claudechat reload` danach: keine weitere Migrationsmeldung, keine Datei ändert sich.

## Fix 5 (0.3.0): Websuche, römische Stufen, Skip, neuer Prompt

Automatisch geprüft: `AnthropicClientTest` (Websuche-Antworten, Textblöcke), `OutputSplitterTest` (Präfix mitten in der Zeile), `HumanizerTest` (römische Stufen), `ConversationWindowsTest` und `ChatServiceTest` (Skip), `ConfigMigrationTest` (Schritt 2→3), `PluginConfigTest` (Kernprompt gegen die Golden-Datei) und `tools/e2e/run_e2e.py` (Skip-Folge, Websuche-Antwort). Offen sind die Punkte mit echtem Client und echtem Key.

- [ ] Eine Frage, die eine Websuche auslöst ("claude welche minecraft version ist aktuell die neueste"): im Chat steht nur die Antwort, nie ein Satz wie "ich schau kurz nach" davor, und nie ein "claude:" mitten in der Zeile.
- [ ] Dieselbe Websuche: Die Antwort ist nicht in zwei Zeilen mitten im Satz zerrissen (Citation-Grenzen).
- [ ] "claude welche verzauberung gibt mehr drops" bzw. eine Frage, die "fortune" nahelegt: Claude schreibt "fortune 3", nie "fortune iii".
- [ ] UNGEPRÜFT: Die deutschen Verzauberungsnamen in `EnchantmentNames.GERMAN_UNVERIFIED` stammen aus dem Gedächtnis (`de_de.json` war nicht erreichbar). In einem deutschen Client die Namen im Amboss/Zauberbuch ansehen und mit der Liste vergleichen (besonders "Vorstoß" für Lunge, "Schusssicher", "Nemesis der Gliederfüßer", "Schnelles Schleichen"). Abweichungen in der Liste korrigieren.
- [ ] Gespräch: "claude erklär mir das nether portal", dann "krass": Claude bleibt still, das Fenster bleibt offen. Danach direkt eine Frage ohne "claude": Claude antwortet.
- [ ] (ab 0.4.0 ersetzt, siehe Fix 6) Zwei Reaktionen in Folge schließen das Fenster nicht mehr.
- [ ] Update einer echten 0.2.1-Installation: Jar tauschen, Server starten. Im Log steht einmal "Upgraded config.yml from version 2 to 3", `config.yml.bak-v2` liegt daneben, `config-version: 3`, `system-prompt` ist der neue Text, ein eigenes `chat-format.public` bleibt. Eine unveränderte `persona.md` ist ersetzt, eine geänderte bleibt mit Warnung.
- [ ] Update einer echten 0.1.3-Installation: beide Stufen in einem Start, beide Sicherungen (`bak-v1`, `bak-v2`) vorhanden, eine eigene `persona.md` erzeugt genau eine Warnung.
- [ ] Zweiter Start danach: keine Migrationsmeldung, keine Datei ändert sich.
- [ ] Die neue Persona (`persona.md`) klingt im Chat wie gewünscht, und der neue Kernprompt verbietet Namensansprache und Ankündigen der Suche: Claude spricht Spieler nicht mit Namen an und sagt nie, dass er sucht.
- [ ] Gespräch: "claude erklär mir das nether portal", dann schnell hintereinander "krass" und eine Frage ohne "claude" (während Claude noch tippt bzw. die Anfrage läuft): Es erscheint keine Tippzeile, und Claude beantwortet die Frage nach "krass". Bei zwei bis drei schnellen Nachrichten kommt eine einzige Antwort auf alle.
- [ ] Mehr als drei schnelle Nachrichten ohne "claude" während einer laufenden Anfrage: nur die letzten drei werden beantwortet.
- [ ] Spieler verlässt den Server oder `/claudechat reset` während einer laufenden Anfrage mit gesammelten Nachrichten: danach kommt keine Antwort auf die gesammelten Nachrichten.

## Fix 6 (0.4.0): Skips, lol, Wiederholungsschutz, Sonnet 5.5, Migration

Automatisch geprüft: `ChatServiceTest` (Skips schließen nie, Name eines anderen Spielers, Wiederholungsschutz), `RecentLinesTest`, `ConversationWindowsTest`, `HumanizerTest` (Schluss-lol), `OutputSplitterTest` (` / `), `AnthropicClientTest` (thinking `between_tools` bei Sonnet 5.5, `disabled` sonst, Fallback, thinking-Block nach der Suche), `ConfigMigrationTest` (Schritt 3→4, alle Ketten), `PluginConfigTest` (Defaults, Kernprompt-Golden) und `tools/e2e/run_e2e.py`. Offen sind die Punkte mit echtem Client und echtem Key.

- [ ] Echter Key mit `claude-sonnet-5-5`: eine normale Anfrage wird beantwortet, im Log steht keine Warnung "API rejected thinking/effort settings" (also akzeptiert die API `thinking: {"type": "between_tools"}`).
- [ ] Mit dem auskommentierten Haiku-Block (Modell und Preise aus der `config.yml` aktiviert) und `/claudechat reload`: Anfragen laufen mit `claude-haiku-5-5`, `/claudechat status` zeigt das Modell, `/claudechat usage` rechnet mit den Haiku-Preisen.
- [ ] Gespräch: "claude erklär mir das nether portal", danach drei bis vier Reaktionen oder Nachrichten an andere Spieler hintereinander ("krass", "lol", "ok"), dann eine Frage ohne "claude": Das Fenster ist noch offen, Claude beantwortet die Frage. Erst nach 60 s seit Claudes letzter Antwort oder nach 8 Zügen ist es zu.
- [ ] Im Fenster schreibt der Spieler an jemand anderen ("Max komm mal", Max ist online): Claude bleibt meistens still, das Fenster bleibt offen. Fragt der Spieler im selben Satz auch Claude etwas, antwortet Claude (im Zweifel antworten).
- [ ] Eine echte Frage mitten im Gespräch ohne "claude" ("und wie viele augen brauch ich für ein portal") wird beantwortet, nicht übersprungen.
- [ ] Rund vier von fünf Antworten, die auf "lol", "xd" oder "haha" enden, kommen ohne dieses Wort im Chat an. Steht nur "lol" da, bleibt die Zeile.
- [ ] Zweimal hintereinander dieselbe Frage stellen: Claude antwortet nicht zweimal mit demselben Satz (Log der Anfragen zeigt eine `repeat`-Zeile, danach die zweite Antwort; im `/claudechat usage` zählen beide Anfragen).
- [ ] Zwei Spieler stellen Claude dieselbe Frage kurz nacheinander: die zweite Antwort wiederholt die erste nicht wörtlich.
- [ ] Eine Frage zu neuem Spielinhalt (Version 26.1 bis 26.3, siehe `knowledge.md`) wird richtig beantwortet oder Claude sagt, dass er es nicht weiß, statt etwas zu erfinden. Bei "such mal ..." läuft die Websuche.
- [ ] Antworten, die das Modell mit ` / ` trennt, erscheinen als zwei Chatzeilen (nie ein Schrägstrich mit Leerzeichen in der Mitte einer Zeile). "und/oder" und "1/2" bleiben heil.
- [ ] Update einer echten 0.3.0-Installation (Jar tauschen, Server starten): Im Log steht einmal "Upgraded config.yml from version 3 to 4", `config.yml.bak-v3` liegt daneben, `config-version: 4`, Modell `claude-sonnet-5-5` samt Sonnet-Preisen (wenn Modell und Preise vorher die Haiku-Defaults waren), neuer Kernprompt, ein eigenes `chat-format.public` bleibt, der Haiku-Kommentarblock steht in der Datei.
- [ ] Dabei: eine geänderte `persona.md` ist ersetzt, die alte Fassung liegt als `persona.md.bak-v3` daneben und das Log nennt beide Sicherungen. Ein geänderter `system-prompt` steht nur noch in `config.yml.bak-v3`.
- [ ] Dabei: Mit eigenem Modell oder eigenen Preisen bleiben beide, und das Log sagt es.
- [ ] Dabei: `knowledge.md` enthält danach den Block "## Neuere Versionen" genau einmal (leere Datei: nur der Block, eigene Datei: eigener Text, Leerzeile, Block). Ein zweiter Start ändert nichts.
- [ ] Update einer echten 0.1.3- und einer 0.2.1-Installation: alle Stufen in einem Start, `bak-v1`/`bak-v2`/`bak-v3` vorhanden (bei 0.2.1 ohne `bak-v1`).

## Fix 7 (0.4.1): Chatformat, Wiederholungsschutz, Migration 4→5

Automatisch geprüft: `ChatTemplateTest` (Stil des Standardformats), `ChatServiceTest` (Wiederholungsschutz, Flag), `RecentLinesTest`, `ConfigMigrationTest` (Schritt 4→5, UTF-8-Bytes, alle Ketten), `PluginConfigTest` (Kernprompt-Golden) und `tools/e2e/run_e2e.py`. Offen sind die Punkte mit echtem Client und echtem Key.

- [ ] Im Chat sieht die Zeile von Claude wie die eines Spielers mit LuckPerms-Rang aus: "[ᴀɪ]" rot und fett (kleine Großbuchstaben A und I, nicht "AI" und nicht "?"), dann "Claude" und "»" grau ohne Fett, die Nachricht weiß. Neben der Zeile eines echten Spielers mit Rang (zum Beispiel LPC) vergleichen: gleiche Abstände, gleiche Farben.
- [ ] Die Kapitälchen "ᴀɪ" kommen auch im Minecraft-Standardfont an (kein Kästchen, kein Fragezeichen). Wenn der Client sie nicht darstellt: Schriftart des Clients prüfen und Rückmeldung geben.
- [ ] `config.yml` im Editor öffnen: "ᴀɪ" steht als Zeichen in der Datei (UTF-8), nicht als `ᴀ`. Nach `/claudechat reload` und nach einem Serverneustart sieht der Chat unverändert aus.
- [ ] Update einer echten 0.4.0-Installation (Jar tauschen, Server starten): Im Log steht einmal "Upgraded config.yml from version 4 to 5", `config.yml.bak-v4` und `persona.md.bak-v4` liegen daneben, `config-version: 5`. Das Log nennt den alten Wert von `chat-format.public` in Anführungszeichen und die Sicherung. `chat-format.public` ist der neue Standard, die Flüsterformate sind unverändert.
- [ ] Dabei: `persona.md` ist die neue Fassung (auch wenn die alte unverändert war), die alte steht in `persona.md.bak-v4`. Ein unveränderter `system-prompt` hat die neue Namenszeile ("Address players by name only when it makes sense."), ein geänderter bleibt, und das Log sagt, dass der neue Standard die Namenszeile geändert hat.
- [ ] Zweiter Start danach: keine Migrationsmeldung, keine Datei ändert sich.
- [ ] Claude spricht Spieler nur noch mit Namen an, wenn es Sinn ergibt (nicht in jeder Antwort).
- [ ] Eine kurze Antwort ("jo", "ja klar") zweimal hintereinander kommt ohne zweite Anfrage durch (Log der Anfragen: keine `repeat`-Zeile). Ein Satz mit mindestens 3 Wörtern, den Claude wörtlich schon gesagt hat, löst weiter genau eine zweite Anfrage aus.
- [ ] Antwortet die zweite Anfrage mit `<<skip>>` (schwer zu provozieren, im Zweifel im Mock-E2E geprüft), erscheint die erste Antwort im Chat und im Log steht `repeat`, dann `skip`.
- [ ] Eine Antwort, die wegen eines vollen Chats verworfen wird (viele Spieler schreiben gleichzeitig), zählt nicht als gesagt: derselbe Satz kommt danach ohne zweite Anfrage durch.

## Fix 8 (0.4.2): Chatformat wie ein LuckPerms-Rang, Migration 5→6

Automatisch geprüft: `ChatTemplateTest` (Farben und Fett je Segment), `ConfigMigrationTest` (Schritt 5→6, Ketten ab 0.4.0, 0.3.0 und 0.1.3, UTF-8-Bytes) und `tools/e2e/run_e2e.py`. Offen sind die Punkte mit echtem Client.

- [ ] Die Zeile von Claude neben die eines Spielers mit LuckPerms-Rang halten: "[" und "]" dunkelgrau und fett, "ᴀɪ" rot und fett, "Claude" grau ohne Fett, "»" dunkelgrau ohne Fett, die Nachricht weiß. Gleiche Abstände, gleiche Farben, kein sichtbarer Unterschied zum Rang-Spieler.
- [ ] Update einer echten 0.4.1-Installation (nur das Jar tauschen): Im Log steht einmal "Upgraded config.yml from version 5 to 6", `config.yml.bak-v5` liegt daneben, `config-version: 6`, `chat-format.public` ist der neue Standard (ᴀɪ und » als Zeichen in der Datei). Zweiter Start: keine Migrationsmeldung.
- [ ] Update einer 0.4.1-Installation mit eigenem `chat-format.public`: Das Format bleibt, im Log steht "chat-format.public is customized, kept: ... (the new default is ...)".

## Feature lock (0.5.0): globale Sperre, Migration 6→7

Automatisch geprüft: `ChatServiceTest` (Sperre, Ausnahmegruppen, Fenster, laufende Anfragen, Persistenz), `ConfigMigrationTest` (Schritt 6→7, Ketten) und `tools/e2e/run_e2e.py` (`lock all`, `unlock`, `lock players`, Neustart). Offen sind die Punkte mit echtem LuckPerms und echtem Client.

- [ ] Mit `/claudechat lock players`: Ein Mitglied der LuckPerms-Gruppe `admin` schreibt `claude hallo` und bekommt eine Antwort.
- [ ] Dasselbe mit einem Spieler, dessen Gruppe nur von `admin` erbt (zum Beispiel `owner` mit `inheritance admin`): Antwortet Claude? Ergebnis notieren. Zählen geerbte Gruppen nicht, muss die Gruppe in `lock.exempt-groups` stehen.
- [ ] Ein normaler Spieler schreibt `claude hallo`: keine Antwort, keine Meldung. `/msg Claude hallo` und `/r` bringen die graue Zeile "Claude ist gerade gesperrt.".
- [ ] Mit `/claudechat lock all` bekommt auch das Admin-Mitglied keine Antwort, `/msg Claude` zeigt die graue Sperrzeile. `/claudechat status`, `usage`, `mood` funktionieren weiter.
- [ ] Ein Spieler mit offenem Gesprächsfenster (Claude hat ihm gerade geantwortet) schreibt nach `lock all` ohne Triggerwort weiter: still ignoriert. Nach `/claudechat unlock` antwortet Claude im selben Fenster, wenn es noch offen ist.
- [ ] Die Sperre überlebt einen Serverneustart und `/claudechat reload` (`/claudechat status` zeigt sie danach noch an). Nach `/claudechat unlock` und einem Neustart ist sie aus.
- [ ] Update einer echten 0.4.2-Installation (nur das Jar tauschen): Im Log steht einmal "Upgraded config.yml from version 6 to 7", `config.yml.bak-v6` liegt daneben, `config-version: 7`, `lock.exempt-groups: ["admin"]` und `messages.locked` stehen in der Datei, eigene Werte sind unverändert. Zweiter Start: keine Migrationsmeldung.

## fix-9 (0.5.1)

- [ ] Ein normaler Spieler ohne Op und ohne `bukkit.broadcast.user` sieht Claudes öffentliche Antwort im Chat (nicht nur der Spieler, der geschrieben hat).
