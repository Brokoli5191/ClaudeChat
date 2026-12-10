# Entscheidungen

Abweichungen und Klarstellungen zur Spezifikation (`docs/SPEC.md`). Neueste Einträge unten. Jeder Eintrag nennt die Phase oder den Fix und den betroffenen Spec-Abschnitt.

## fix-2 / Spec 9: `claudechat.use` gilt auch für Chat-Trigger, /msg und /r

`claudechat.use` sperrt nicht nur die einfachen `/claudechat`-Befehle, sondern auch das Ansprechen von Claude. Das war die Absicht hinter Spec 9 ("Zugriff und Missbrauch").

- Ohne die Permission wird ein Spieler behandelt wie ein gesperrter Spieler.
- Chat-Trigger: wird still ignoriert (keine Tippzeile, kein Cooldown, kein Mood-Wurf, kein API-Call, kein Budget).
- `/msg` (inklusive `tell`, `w` und `minecraft:`-Varianten) und `/r`: grau `messages.blocked`.
- Default bleibt `true`.
- Geprüft wird auf dem Main-Thread in `ChatService`, nie im asynchronen Chat-Listener.
- `/claudechat simulate` (nur Konsole) bekommt `claudechat.use` fest zugesprochen, damit der E2E-Test weiter läuft. Andere Permissions haben simulierte Spieler nicht.

## fix-3 / Spec 3: Betteln und Schmollen sind entfernt

Der Nutzer fand den Plead-Mechanismus nervig. `PLEAD`, `FORCED_YIELD`, der Schmoll-Zustand, das Tag `<<yield>>`, `mood.force-yield-after`, `mood.sulk-timeout-minutes` und der Block `[original question]` im User-Turn sind komplett entfernt (Code, Config, Spec, Tests, E2E, TESTPLAN, `/claudechat mood` und `debug`).

- Nach `REFUSE` bekommt der Spieler dasselbe Flag wie nach `REDIRECT`. Seine nächste Anfrage ist `ANSWER` ohne Würfeln. Das Flag läuft nie ab, `/claudechat reset` löscht es. Das REFUSE-Paar steht weiter im Verlauf.
- `mood.refuse-cooldown-minutes` (10) bleibt, bedeutet aber jetzt: Kein neues `REFUSE` für diesen Spieler, bis die Zeit seit seinem letzten `REFUSE` vergangen ist (früher: seit dem Ende des Schmollens).
- Neue Defaults: `mood.refuse-chance` 0.10, `mood.derail-chance` 0.05, `redirect.chance` bleibt 0.10, `events.join-quit` und `events.sleep` false.
- Für bestehende Server gibt es eine Upgrade-Migration, siehe den letzten Eintrag von fix-3.

## fix-3 / Spec 3.2 und 3.5: Flag und Gesprächsfenster (Entscheidung des Orchestrators)

Eine Nachricht ohne Trigger im Gesprächsfenster ist immer `CONTINUE`, nie `ANSWER`, weil nur `CONTINUE` überspringen kann. Ein offenes Flag (nach REFUSE oder REDIRECT) wird von der nächsten Anfrage verbraucht, bei der tatsächlich eine Modellantwort gesendet wird: eine Anfrage mit Trigger oder privat (`ANSWER` ohne Würfeln) oder ein `CONTINUE`, der nicht übersprungen wird. Ein übersprungener `CONTINUE` lässt das Flag stehen. Fehlgeschlagene Anfragen lassen es ebenfalls stehen. Umsetzung: `MoodService.consumeFlag`, aufgerufen in `ChatService`, wenn die CONTINUE-Antwort kein Skip ist.

## fix-3 / Spec 3.5: Namensprüfung beendet das Fenster (Entscheidung des Orchestrators)

Enthält eine Nachricht ohne Trigger den Namen eines anderen Online-Spielers, ist sie keine Anfrage und das Fenster endet. Verglichen wird case-insensitive als ganzes Wort mit derselben Grenzregel wie die Trigger-Regex (kein Buchstabe, keine Ziffer, kein `_` direkt davor oder dahinter). „_Sanax“ und „Max“ treffen, „Maxi“ enthält nicht „Max“. Eigener Name des Absenders zählt nicht als „anderer Spieler“ (eigene Entscheidung, sonst würde „ich bin max“ das Fenster beenden). Der Vergleich läuft auf dem Main-Thread (`NameMention`).

## fix-3 / Spec 3.5: Details des Gesprächsfensters (eigene Entscheidungen)

- Das Fenster öffnet bzw. verlängert sich in dem Moment, in dem die letzte Zeile der öffentlichen Antwort gesendet wurde (Callback des `ReplyDispatcher`). Eine Antwort, bei der nach dem Aufbereiten keine Zeile übrig bleibt, öffnet nichts. Ein Spieler, der inzwischen offline ist, bekommt kein neues Fenster. Eine vom Dispatcher wegen voller Warteschlange verworfene Antwort öffnet ebenfalls ein Fenster (Randfall, bewusst nicht behandelt).
- Verlängern erweckt kein bereits beendetes Fenster (Skip, Namensprüfung, Quit, Reset, Max-Züge) wieder zum Leben. Ein Fenster, das nur während des laufenden Aufrufs abgelaufen ist, wird dagegen verlängert.
- Der Zugzähler zählt, sobald die CONTINUE-Anfrage angenommen wurde, auch wenn der API-Aufruf danach scheitert. Nach der `max-turns`-ten Antwort ist das Fenster zu.
- Reihenfolge in `CONTINUE`: Fenster offen? → Name eines anderen Spielers (beendet das Fenster) → bereits in flight (still ignoriert) → gesperrt, ohne `claudechat.use`, Budget, kein Key, keine freie Kapazität (alles still ignoriert, Fenster bleibt).
- Fehler bei einer `CONTINUE`-Anfrage (API-Fehler, unerwarteter Fehler) bleiben still für den Spieler, wie auch kein Key. Sie landen im Log, in der Diagnose und im Request-Log (`error_*`). Begründung: Eine Nachricht, die nie an Claude gerichtet war, soll keine Systemmeldung auslösen.
- Ein `<<skip>>` in `CONTINUE` hat Vorrang vor dem Rollenausfall-Check und vor der Behandlung leerer Antworten.
- Das Fenster gilt auch bei `mood.enabled: false`, denn es hat mit dem Würfeln nichts zu tun. `chat-word: false` schaltet auch die Fenster ab, weil sie nie geöffnet würden.
- `/claudechat simulate <name> public <text>` geht durch `ChatService.handlePublic`. Eine simulierte öffentliche Nachricht ohne „claude“ und ohne offenes Fenster wird also ignoriert, wie im echten Chat.
- `DiagnosticsService` zählt Skips getrennt (`skipsToday`). `/claudechat mood` zeigt sie als „Davon continue mit skip“.

## fix-3 / Spec 2.1: Präfix-Entfernung im OutputSplitter

- „-“ wird nur als Listenzeichen entfernt, also wenn Leerraum folgt (Entscheidung des Orchestrators). „-200 64 -300“ am Zeilenanfang bleibt unverändert. Eigene Ergänzung: Eine Zeile, die nur aus „-“ besteht, wird ebenfalls entfernt und dann verworfen.
- Anführungszeichen werden nur entfernt, wenn erstes und letztes Zeichen ein Paar bilden und im Inneren das schließende Zeichen nicht mehr vorkommt. So bleibt `'hi' und 'du'` unverändert, `'hi'` wird zu `hi`.
- Präfixe werden nur am Zeilenanfang und nur bei Modellausgabe entfernt, nie in Poolzeilen.

## fix-3 / Spec 2.1 und 11: `output.max-lines` gilt nur für Modellausgabe

`output.max-lines` ist jetzt 2 und begrenzt nur Modellausgaben. Zeilen aus `refusals.txt` und `redirects.txt` (sowie `messages.typing` und die Notfall-Zeilen) behalten alle ihre `|`-Teile (`OutputSplitter.splitPool`: nur Beistriche entfernen und auf `max-line-chars` kürzen). Vorher hat `max-lines` auch Poolzeilen abgeschnitten. `refusals.txt` enthält „bin afk | eig nd | aber für dich schon“, und das Abschneiden auf zwei Teile hätte den Sinn ins Gegenteil verkehrt.

## fix-3 / Spec 4: Tippfehler nur in Zeilen mit mindestens vier Wörtern

`humanize.typo-chance` ist 0.04. Ein Wort ist ein durch Leerraum getrenntes Token. Zeilen mit weniger als vier Wörtern bekommen nie einen Tippfehler, und für sie wird auch nicht gewürfelt.

## fix-3 / Spec 8: ein gemeinsames Budget für `onDisable`

Chat-Service-Wartezeit, HttpClient-Shutdown und DB-Close teilen sich 5 Sekunden über eine einzige Deadline (`ShutdownBudget`). Jeder Schritt bekommt, was davon noch übrig ist (früher 5 s + 0,5 s + 5 s nacheinander). Ist das Budget nach einem Schritt aufgebraucht, bekommen die späteren Schritte 0 s: der HttpClient wird sofort abgebrochen, der SQLite-Executor ohne Wartezeit beendet. Ein fehlschlagender Schritt hält die folgenden nicht auf.

## fix-3 / Spec 5.1: neuer Kernprompt

Der Default-`system-prompt` in `config.yml` und der Prompt in Spec 5.1 sind der vom Nutzer gelieferte Text, Zeichen für Zeichen. Der Platzhalter heißt `{server_version}` und wird von `PromptBuilder.buildSystem` mit genau diesem Namen ersetzt. Abgesichert wird das in `PluginConfigTest`: Der geparste YAML-Wert muss der Golden-Datei `src/test/resources/kernprompt.txt` entsprechen (nur der letzte Zeilenumbruch darf abweichen), und `docs/SPEC.md` muss den Text enthalten.

## fix-3: persona.md

`persona.md` ist ausgetauscht (separater Commit). Im Code hängt nichts an ihrer Struktur: `PromptBuilder` hängt den ganzen Inhalt unter `# Persona` an, es gibt keine Abschnittsnamen im Code.

## fix-3 / Spec 11: Upgrade-Migration für 0.1.x

Der Nutzer hat entschieden: Die Migration wird gebaut (ersetzt die frühere Vorgabe „keine Migration“). `saveResource` überschreibt nie, also liefe ein aktualisierter Server mit alter Config und alter Persona weiter. Details in Spec 11 („Upgrade von älteren Versionen“).

- `config-version` ist ein neuer Top-Level-Schlüssel (bundled `2`), fehlt er, ist es Version 1. Migriert wird schrittweise, jeder Schritt eine eigene Einheit (`ConfigMigration.STEPS`), in `PluginState.load`, also beim Start und bei Reload. Idempotent, weil danach `config-version: 2` in der Datei steht.
- Der Default von 0.1.3 (`git show fe70950`) liegt für `config.yml` und die vier Textdateien unter `src/main/resources/migration/v1/`. Die Kopien von `refusals.txt`, `redirects.txt` und `knowledge.md` sind identisch mit den aktuellen Dateien (per Test abgesichert), dort ändert die Migration nichts.
- Eigene Entscheidungen: Die neue Datei wird mit `YamlConfiguration` aus dem neuen Default aufgebaut und gespeichert. Kommentare bleiben erhalten, die Schreibweise der Werte wird dabei vereinheitlicht (Listen im Blockstil, Strings ohne unnötige Anführungszeichen). Die Textdateien werden nur im Rahmen dieses Schritts behandelt (nicht bei jedem Laden), damit die Warnung für eine eigene `persona.md` genau einmal erscheint. Schlägt die Migration fehl, wirft der Reload (strict) einen Fehler und behält den alten Stand, beim Start wird gewarnt und mit den Dateien weitergearbeitet, wie sie sind. Die Zusammenfassung zeigt nur Schlüsselnamen, nie Werte.

## fix-4 / Spec 3.5: `<<skip>>` außerhalb von CONTINUE

- Eine Antwort mit `<<skip>>` in einem anderen Modus als CONTINUE ist eine fehlgeschlagene Antwort, kein Antworttext. Ergebnis im Request-Log: `skip_outside_continue` (mit dem echten Modus). Der Mood-Checkpoint wird wiederhergestellt, sodass ein offenes REFUSE/REDIRECT-Flag bleibt. Ein API-Refusal behält den Vorrang.
- Eigene Entscheidung: In `/claudechat debug` erscheint der Fall unter den letzten Fehlern (`DiagnosticsService.error`), nicht als eigener Zähler. `skipsToday` zählt weiter nur CONTINUE-Skips.

## fix-4 / Spec 6.1: leere Verlaufsteile

- Drei Schichten: `MemoryService.record` speichert kein Paar mit leerem oder Leerraum-Teil (Debug-Zeile), `PromptBuilder.fitHistory` lässt solche Paare ganz weg, und ein Cleanup beim Start löscht vorhandene. Der Cleanup nutzt `PRAGMA user_version` (es gab keinen allgemeinen Migrationsmechanismus, nur die `outcome`-Spalte per `table_info`), läuft einmal pro Datenbank (0 auf 1) auf dem SQLite-Thread und loggt die Anzahl, wenn sie größer als 0 ist.
- `AnthropicClient` überspringt leere Paare schon seit früher. Der Test über den ganzen Pfad (history.db, Memory, PromptBuilder, Request-Body am Mock) sichert das Ergebnis, ist aber wegen dieser letzten Schicht auf altem Code nicht rot.


## fix-5 / Spec 7: nach einer Websuche zählt nur der Text nach dem letzten Such-Block

Enthält die Antwort einen `server_tool_use`- oder `web_search_tool_result`-Block, zählen nur die `text`-Blöcke nach dem letzten solchen Block. Text davor und dazwischen ("ich schau kurz nach welche version aktuell die neueste ist.") wird verworfen. Echter Fall aus dem Servertest: "ich schau kurz nach welche version aktuell die neueste ist.claude: java 26.3 ist die neueste".

## fix-5 / Spec 7: Textblöcke werden mit Zeilenumbruch verbunden, außer an Citation-Grenzen (Orchestrator-Entscheidung)

Das weicht von der wörtlichen Vorgabe des Nutzers ("immer ein Zeilenumbruch") ab, aus diesem Grund: Die API zerlegt einen Satz an Citation-Grenzen in mehrere `text`-Blöcke. Citations sind bei der Websuche immer an. Das Beispiel aus der offiziellen Doku liefert nach dem Suchergebnis `"Based on the search results, "` und danach `"Claude Shannon was born on April 30, 1916, ..."` mit `citations`. Ein Zeilenumbruch dazwischen würde einen Satz in zwei Chatnachrichten reißen.

- Regel: Zwei benachbarte Textblöcke werden genau so aneinandergehängt, wie sie kamen, wenn einer von beiden ein nicht leeres `citations`-Feld hat. Jede andere Grenze bekommt `\n`. Textblöcke werden sonst nie direkt verklebt (auch ohne Websuche nicht).
- Eigene Entscheidung: Gilt für "benachbart" nach dem Verwerfen der Blöcke vor dem letzten Such-Block, andere Blocktypen (zum Beispiel `thinking`) dazwischen ändern die Nachbarschaft nicht.

## fix-5 / Spec 2.1: `claude:` mitten in der Zeile

`OutputSplitter` teilt eine Zeile zusätzlich an jedem `claude:` mitten in der Zeile und entfernt es: ohne Beachtung der Groß- und Kleinschreibung, nur wenn davor kein Buchstabe, keine Ziffer und kein `_` steht. Leere Teile entfallen, auf jeden Teil wirkt die Präfix-Entfernung, alles vor `max-lines`. Das ist ein Netz für verklebte Blöcke. Eigene Entscheidung: Die Präfix-Entfernung am Zeilenanfang läuft zuerst auf der ganzen Zeile (sonst bliebe von "[AI] claude: hi" ein "[AI]" übrig), dann wird geteilt.

## fix-5 / Spec 4: römische Verzauberungsstufen im Humanizer

- `ii`, `iii`, `iv` werden überall zu 2, 3, 4 (ganze Tokens, Grenze: kein Buchstabe, keine Ziffer, kein `_` davor oder danach, wie bei der Trigger-Regex). `i`, `v`, `x` werden nur direkt nach einem Verzauberungsnamen zu 1, 5, 10 (genau ein Leerzeichen, mehrteilige Namen). Läuft vor dem Kleinschreiben, nur auf Modellausgabe-Zeilen im Humanizer. Eigene Entscheidung: Ist `humanize.enabled: false`, findet auch die Umwandlung nicht statt, weil sie Teil des Humanizers ist.
- Namensliste in `EnchantmentNames`. Englisch: alle `enchantment.minecraft.*`-Werte der `en_us.json` im Paper-26.3-Jar, 44 Schlüssel, 43 verschiedene Namen ("Sweeping Edge" hat zwei Schlüssel). Die beiden Flüche (Binding, Vanishing) sind ausgenommen, sie haben keine Stufen: 41 Namen. Die Einstufer ohne Stufe (zum Beispiel Mending) bleiben drin, schaden nicht.
- Deutsch: **ungeprüft**, aus dem Gedächtnis geschrieben (41 Namen), weil `de_de.json` nicht erreichbar ist (`resources.download.minecraft.net` ist nicht freigegeben). Im Testplan steht ein Punkt, die Liste in einem deutschen Client zu prüfen. Unsichere Kandidaten: "Vorstoß" (Lunge), "Schusssicher", "Nemesis der Gliederfüßer", "Schnelles Schleichen".

## fix-5 / Spec 3.5: Skip schließt das Fenster nicht mehr

- Ein `<<skip>>` schließt das Fenster nicht und verlängert es nicht (der Ablauf bleibt), zählt aber als Zug gegen `max-turns`. Der zweite Skip in Folge schließt es. Eine gesendete Antwort setzt den Zähler zurück und verlängert wie bisher. Rest unverändert: nichts gesendet, kein Paar, Ergebnis `skip`, Kosten erfasst, Flag bleibt.
- Grund aus dem Servertest: "krass" wurde zu Recht übergangen, die Frage direkt danach aber auch, weil der Skip das Fenster geschlossen hatte.
- Eigene Entscheidung: Der Skip-Zähler gehört zum Fenster (Feld in `ConversationWindows`), `open` startet mit 0.

## fix-5 / Spec 5.1 und 11: neuer Kernprompt, `config-version` 3

- Der Default-`system-prompt` in `config.yml` und Spec 5.1 ist der gelieferte Text (sha256 `3ae02f97...`), die Golden-Datei `src/test/resources/kernprompt.txt` ist angepasst. Neu: Zahlen als Ziffern (auch Stufen), keine Namensansprache, die Suche nie ankündigen, bei Unsicherheit "sag, dass du es nicht weißt" statt "kp", bei CONTINUE reine Reaktionen wie "krass" überspringen. `persona.md` ist schon im Commit davor ausgetauscht.
- Migrationsschritt 2→3 nach dem Muster von 1→2, jetzt als gemeinsame Methode `upgrade(from, oldPrefix, newPrefix)`. Die Defaults von 0.2.x liegen unter `migration/v2/` (Kopien aus Release 0.2.1, `git show c1f777f:...`, 0.2.0 ist identisch). `migration/v1/` bleibt unverändert.
- Eigene Entscheidung: Schritt 1→2 hat bisher den mitgelieferten Default als Ziel benutzt. Weil das jetzt der v3-Stand ist, ist das Ziel von 1→2 der v2-Default (`migration/v2/`), sonst würde die Persona von 1→2 schon die v3-Persona bekommen und 2→3 nichts mehr tun. So geht eine 0.1.3-Installation durch beide Stufen, mit zwei Sicherungen (`bak-v1`, `bak-v2`).
- Eigene Entscheidung: Warnungen werden pro Migrationslauf entdoppelt, weil eine eigene `persona.md` sonst von beiden Stufen die gleiche Warnung bekäme.

## fix-5 / Spec 3.5: Nachrichten während einer laufenden Anfrage werden gesammelt (Entscheidung des Nutzers)

- Bisher wurde eine Nachricht ohne Trigger, während der Spieler schon eine Anfrage in flight hatte, still ignoriert (fix-3). Jetzt wird sie gesammelt (höchstens 3, die älteste fällt weg, keine Tippzeile, keine Systemmeldung) und nach der Anfrage als eine einzige `CONTINUE`-Anfrage gesendet, wenn das Fenster dann noch offen ist. Texte durch `\n` getrennt, im Verlauf ein User-Teil. Sonst werden sie verworfen. Nachrichten mit Triggerwort bleiben unverändert (Tippzeile).
- Grund: Im echten Fall wurde "krass" übersprungen und die direkt danach getippte Frage ging verloren, vermutlich weil sie eintraf, während die "krass"-Anfrage noch lief.

## fix-5 / Spec 3.5: Details des Sammelns (Entscheidungen des Orchestrators)

- Die Sammelanfrage zählt als ein Zug gegen `max-turns`.
- Beim Abarbeiten gelten die stillen Prüfungen wie bei jedem `CONTINUE`: gesperrt, ohne `claudechat.use`, Budget, Kapazität, kein Key. Danach wird still verworfen.
- Verworfen wird auch bei Quit, `/claudechat reset` und Plugin-Shutdown.
- Das Abarbeiten läuft auf dem Main-Thread dort, wo der In-flight-Platz freigegeben wird, nach Skip-Zählung und Fensterverlängerung der fertigen Anfrage. Eine gesammelte Nachricht startet nie eine zweite Anfrage parallel.

## fix-5 / Spec 3.5: Umsetzung des Sammelns (eigene Entscheidungen)

- Die Prüfung "Fenster offen" und die Namensprüfung laufen beim Eintreffen jeder Nachricht, beim Abarbeiten wird nur noch geprüft, ob das Fenster offen ist (die Namensprüfung der einzelnen Nachrichten ist ja schon bestanden).
- Der Chat-Kontext (`[recent chat]`) der Sammelanfrage wird beim Abarbeiten genommen, nicht beim Eintreffen der ersten Nachricht, damit er die Antwort der gerade beendeten Anfrage enthält.
- Das Sammeln liegt in `ChatService` (Map pro Spieler, nur der Name des letzten Absenders wird gemerkt), nicht in `ConversationWindows`. `/claudechat reset` und Quit rufen `ChatService.endConversation`, das Fenster und gesammelte Nachrichten zusammen verwirft.
- E2E: Der Mock antwortet auf "krass" mit 1,5 s Verzögerung, damit die Frage dazwischen in flight gesammelt wird.

## fix-6 / Spec 3.5: Skips schließen das Fenster nie, Namensregel entfällt (Entscheidung des Orchestrators)

- Das Fenster endet nur durch Timeout (`window-seconds`, gemessen ab Claudes letzter gesendeter Antwort, unverändert) oder `max-turns`. Die Regel "zwei Skips in Folge schließen es" (fix-5) ist weg, ebenso der Skip-Zähler in `ConversationWindows`.
- Nach dem Wortlaut des Nutzers ("nur durch Timeout oder max-turns") entfällt auch die Namensprüfung (fix-3): Eine Nachricht ohne Trigger, die den Namen eines anderen Online-Spielers enthält, ist eine normale `CONTINUE`-Anfrage, das Modell entscheidet über `<<skip>>` (der neue Kernprompt sagt: an andere gerichtet überspringen, im Zweifel antworten). `NameMention` und `NameMentionTest` sind gelöscht, nichts anderes benutzte sie.
- Unverändert: Ein Skip verlängert das Fenster nicht und zählt als Zug gegen `max-turns`. Quit, `/claudechat reset` und Plugin-Shutdown verwerfen Fenster und gesammelten Stapel (Aufräumen, keine Gesprächslogik). `/claudechat mood` und `debug` zeigten nie eine Skip-Serie, dort war nichts zu ändern.

## fix-6 / Spec 4: Schluss-lol im Humanizer (Entscheidung des Orchestrators, Umsetzung eigene Entscheidung)

- Regeln des Orchestrators: nur `lol`, `xd`, `haha` (ohne Beachtung der Groß- und Kleinschreibung), nur als letztes durch Leerraum getrenntes Wort, Satzzeichen dahinter fallen mit weg, Leerraum davor wird getrimmt, eine Zeile nur aus dem Wort bleibt, eine Würfelung pro Zeile mit dem Wort (mit dem einspeisbaren `Random`), vor den übrigen Schritten, nur Modellausgabe, `humanize.enabled` gilt.
- Eigene Entscheidung: "Satzzeichen" sind alle Unicode-Zeichen der Klassen `\p{P}` und `\p{S}` direkt hinter dem Wort. Gewürfelt wird nur bei Zeilen, in denen das Wort steht, andere Zeilen ziehen keine zusätzliche Zufallszahl.
- Eigene Entscheidung: Poolzeilen gehen durch `Humanizer.humanizePool`, das nur diesen einen Schritt auslässt. Sonst würde der Humanizer (der nach Spec 4 auch Poolzeilen bearbeitet) mitgelieferten Inhalt wie "lol nein" oder künftige Zeilen mit Schluss-lol verändern.
- Neuer Schlüssel `humanize.strip-trailing-lol-chance` (0.8), das fünfte Feld von `PluginConfig.Humanize`.

## fix-6 / Spec 6.4: Wiederholungsschutz (Entscheidung des Orchestrators, Umsetzung eigene Entscheidung)

- Vorgaben des Orchestrators: zeilenweiser Vergleich nach `OutputSplitter` samt `max-lines`, vor dem Humanizer, normalisiert (klein, Satzzeichen weg, Leerraum zusammengezogen); Quellen: die letzten 8 Zeilen an diesen Spieler und die letzten 8 öffentlichen Zeilen; Wiederholung höchstens einmal, Note-Zeile als eigene letzte Zeile des User-Turns; gilt für jede Modellantwort außer Skip und Pool; derselbe In-flight-Platz ohne zweiten Permit, Cooldown, Tippzeile oder Zug; beide Kosten erfasst, erster Request mit `repeat` im Log; scheitert die Wiederholung, geht die Originalantwort raus; Verlauf ohne Note; Laune nur für die gesendete Antwort.
- Eigene Entscheidung: `RecentLines` ist synchronisiert (jede Methode), weil es billig ist und keine Annahme über den Thread braucht. Nicht persistent, ein Neustart beginnt leer. Pro Spieler wird bei Quit und Reset gelöscht, die öffentlichen 8 bleiben.
- Eigene Entscheidung: Gemerkt werden die Zeilen beim Einreihen der Antwort (nach dem Offline-Check bei Whispers), nicht gemerkt werden verwerfbare Tippzeilen. Poolzeilen werden in der Form gemerkt, in der sie gesendet werden (`splitPool`).
- Eigene Entscheidung: Rollenbrüche (Ersatz durch eine Poolzeile) werden nicht auf Wiederholung geprüft. Ein Retry-Ergebnis läuft sonst durch den normalen Pfad (Skip, `skip_outside_continue`, Rollenbruch, Refusal); nur "API-Fehler, leer, Refusal/blank" ergibt die Originalantwort, mit dem Fehler-Ergebnis im Log. Der Retry hält keinen globalen Permit (der erste wurde schon freigegeben), `beginApi()` deckt ihn aber für den Shutdown ab. Wegen der Kommateilung des `OutputSplitter` bei `max-lines: 2` wird auch ein einzelnes Satzstück ("jo") als Wiederholung erkannt.
- Der Request-Log-Wert `repeat` steht in README und Spec.

## fix-6 / Spec 7: Modell Sonnet 5.5 und Thinking (Entscheidung des Orchestrators)

- Default `claude-sonnet-5-5`, Preise 2.0 / 10.0 / 0.10 / 2.50 / 10.0 pro 1000 Suchen. Ein auskommentierter Block für `claude-haiku-5-5` (0.10 / 0.50 / 0.01 / 0.125 / 10.0) steht in der `config.yml`.
- Sonnet 5.5 lehnt `thinking: {"type": "disabled"}` mit 400 ab. Gesendet wird `{"type": "between_tools"}` bei der exakten ID `claude-sonnet-5-5` (auch mit Suffix, das so beginnt), sonst `disabled`. Der Laufzeit-Fallback auf `adaptive` (400 mit thinking/effort/output_config) bleibt für beide. Effort bleibt `low`, die Websuche `web_search_20250305`.
- Eigene Entscheidung: Im Kommentarblock stehen die Haiku-Zeilen als `# model: ...` (mit Leerzeichen), weil Bukkits YAML-Writer beim Speichern nach `#` ein Leerzeichen einfügt. Nur so ist der Block nach der Migration byteweise derselbe wie bei einer frischen Installation.
- E2E: Der Body-Check erwartet jetzt `claude-sonnet-5-5` und `between_tools`, der Mock antwortet standardmäßig mit dieser Modell-ID.

## fix-6 / Spec 11: Migration auf config-version 4 (Entscheidung des Nutzers, Details des Orchestrators)

- Schritt 2→3 zielt jetzt auf `migration/v3/` (Kopie von Release 0.3.0, Commit 2835d5a), Schritt 3→4 auf den mitgelieferten Default. So geht jede ältere Installation durch jeden Schritt mit eigener Sicherung.
- `model` und die fünf Preise werden als Einheit behandelt (Orchestrator): Nur wenn `model` noch `claude-haiku-5-5` ist **und** alle Preise numerisch den v3-Defaults entsprechen, gibt es beide neu. Sonst bleiben alle sechs Werte, auch einzelne, die für sich dem alten Default entsprächen. Das Log sagt es.
- `system-prompt` und `persona.md` werden immer ersetzt (Wunsch des Nutzers). Sicherungen: `config.yml.bak-v3` (normale Schrittsicherung) und `persona.md.bak-v3`. Ist `persona.md.bak-v3` schon belegt, heißt die Sicherung `persona.md.bak-v3.2` usw. (eigene Entscheidung, damit nie eine Sicherung überschrieben wird).
- Eigene Entscheidung: Eine Warnung "eigene `persona.md` behalten" aus Schritt 1→2 oder 2→3 derselben Migration wird verworfen, wenn Schritt 3→4 die Datei ersetzt, weil sie dann falsch wäre.
- `knowledge.md`: war leer (v3-Default) → neuer Default. Sonst Block anhängen (Leerzeile davor, Zeilenumbruch am Ende), außer es gibt schon die Zeile `## Neuere Versionen` (getrimmt). Eigene Entscheidung: Ist der mitgelieferte Default selbst leer, ändert sich nichts; besteht die eigene Datei nur aus Leerraum, wird sie so behandelt wie jede eigene Datei (der Block steht dann allein).
- Der Kommentarblock mit Haiku bleibt erhalten (Test), die Preise-Reihenfolge und andere Kommentare auch.

## fix-6 / Spec 5.2: Default von `knowledge.md` (Faktencheck des Orchestrators)

Der gelieferte Entwurf wurde vor dem Einbau gegen die offiziellen Changelogs geprüft (minecraft.net-Artikel zu Java 26.1, 26.2, 26.3 und den Snapshots, feedback.minecraft.net). WebFetch war für beide Domains gesperrt (nicht auf der Allowlist), geprüft wurde deshalb über die Snippets der Websuche. Was nur im Wiki, auf Mojira oder in Fremd-Guides stand, ist rausgeflogen. Den Geysir hat der Orchestrator mit einer eigenen Suche gegengeprüft.

Korrekturen:
- 26.2 heißt "Chaos Cubed", nicht "Chaos Cubes". Monate ergänzt: 26.2 Juni 2026 (16. 6.), 26.3 September 2026 (15. 9.).
- Babymobs: kein neuer Babymob, sondern neue Optik für die meisten Babymobs ("revamped the visuals of most baby mobs").
- Goldener Löwenzahn: wird auf das Baby "benutzt", nicht gefüttert.
- Namensschild: "beliebiges" Metallnugget explizit.
- Geysir: potent sulfur über einem Magmablock **oder Lavablock**, unter 1 bis 4 Wasserquellen. Mit Magma Ausbrüche in zufälligen Abständen, mit Lava ununterbrochen (Lava seit 26.2 Snapshot 7, in Snapshot 5 nur Magma). Schleudert auch Spieler hoch ("Geysers can send players (and mobs) skywards"). Entfernt: "mehr Wasser macht die Fontäne höher" (offiziell skaliert nur die Partikelgröße mit `water_blocks`, die Höhenangaben stehen nur im Wiki).
- "Baden in potent sulfur macht krank" ersetzt: potent sulfur unter Wasser erzeugt an der Oberfläche ein Gas, das Übelkeit (Nausea) verursacht.
- Schwefelwürfel: nur große lassen sich mit dem Eimer fangen. Ein aufgenommener Block bestimmt die Bewegung (Eis: schnell und rutschig, Metall: langsam und kaum Sprünge statt "schwer"). Entfernt: "Aussehen ändert sich" (kein offizieller Beleg).
- Friedlich: Zombiepferde entfernt (nur Mojira MC-307946). Ozelots (MC-1788) und Piglins (MC-186131, 26.2 Snapshot 4) bestätigt.
- Regalpilze heißen offiziell Shelf Mushroom, deutsch jetzt "Baumpilze".
- Abandoned camps: Karten führen zu anderen Camps und zu Bauwerken wie antiken Stätten, Minen und Wüstentempeln (Java nennt Ancient City, Trial Chambers, Mineshaft, Desert Pyramid, Jungle Pyramid). "Anwesen und Monumente" war falsch, diese Karten wurden in 26.3 nur umbenannt.
- Kissen: "mit Shift steht man auf" entfernt (nur Fremd-Guides).
- Strohbett: ergänzt, dass es im Nether und im End beim Schlafversuch zerstört wird.

Unverändert bestätigt: Notenblock auf Kupferblock (Trompete), Schwefelhöhlen mit Quellen und Geysiren an der Oberfläche, Schwefel- und Zinnober-Blockfamilien, Disc "Bounce", dappled forest (Pappeln, rote Sträucher, Laubstreu, nahe kalten Biomen), Strohbett 3 Heuballen ergeben 4, Treppen und Stufen aus Wolle und Beton, Zuschauer benutzen Portale (MC-46421).

Quellen:
- https://www.minecraft.net/en-us/article/minecraft-java-edition-26-1
- https://www.minecraft.net/en-us/article/minecraft-java-edition-26-2
- https://www.minecraft.net/en-us/article/minecraft-java-edition-26-3
- https://feedback.minecraft.net/hc/en-us/articles/46690753273997-Minecraft-Java-Edition-26-2
- https://feedback.minecraft.net/hc/en-us/articles/48913133328013-Minecraft-Java-Edition-26-3
- https://www.minecraft.net/en-us/article/minecraft-26-1-snapshot-5, -7, -11
- https://www.minecraft.net/en-us/article/minecraft-26-2-snapshot-1, -4, -5, -7
- https://www.minecraft.net/en-us/article/minecraft-26-3-snapshot-1, -3, -7
- https://feedback.minecraft.net/hc/en-us/articles/47424728811149-Minecraft-Java-Edition-26-3-Snapshot-4
- https://www.minecraft.net/en-us/article/chaos-cubed-official-release-date
- https://www.minecraft.net/en-us/article/play-chaos-cubed-today
- https://www.minecraft.net/en-us/updates/wilderness-bound-drop

## fix-6: Web-Edits auf `main` (Entscheidung des Orchestrators)

- Beim Release-Push war `main` nicht mehr auf 0.3.0 (2835d5a): drei Web-Edits des Nutzers vom 6. 12. 2026, 18:01 bis 18:33 Wiener Zeit (10b25e6 und 853ebf4 an `persona.md`, 0adfec9 an `redirects.txt`). Sie liegen zeitlich vor dem fix-6-Auftrag (19:08 Wiener Zeit).
- `persona.md`: Der fix-6-Auftrag verlangt, die Persona wörtlich durch v4 zu ersetzen. Der spätere, ausdrückliche Auftrag gilt, der Merge-Konflikt ist zugunsten von v4 gelöst. Die Web-Edits bleiben in der Git-History (853ebf4) und sind nicht im Release: "clownst herum", "der wichtigste Spieler", Namensansprache "nur wenn sinnvoll" (widerspricht auch "Don't address players by name." im Kernprompt v4), Insider bis auf _Sanax entfernt, Beispiele "was wo finden?" und "bau selber", die beiden `<<skip>>`-Beispiele entfernt.
- `redirects.txt`: Die entfernte Zeile "ich bin nd die hotline | frag {alias}" kollidiert mit nichts und ist übernommen. Die Migration 3→4 ersetzt eine unveränderte `redirects.txt` von 0.3.0 nach der allgemeinen Regel durch die neue, eine geänderte bleibt mit Warnung.

## fix-7 / Spec 5.1: Kernprompt v5 (Entscheidung des Orchestrators)

Nur die Namenszeile ändert sich: "- Address players by name only when it makes sense." statt "- Don't address players by name." (sha256 `554953d1...`). Default-`system-prompt` in `config.yml`, Spec 5.1 und Golden-Datei `src/test/resources/kernprompt.txt`. Die `persona.md` (zusammengeführt) kam fertig vom Orchestrator und ist unverändert.

## fix-7 / Spec 2.2: Chatformat und UTF-8 (Entscheidung des Orchestrators, Prüfung eigene Entscheidung)

- Default `chat-format.public` ist `&c&l[ᴀɪ] &7{name} &7» &f{message}` (U+1D00 U+026A, U+00BB). Die Zeile soll aussehen wie die eines Spielers mit LuckPerms-Rang. Ein Farbcode setzt die Formatierung zurück, deshalb sind Name und "»" nicht fett.
- Geprüft an den Bytecodes des Paper-API-Jars (26.3 build 273, kein Sources-Jar vorhanden, `javap -c`): `FileConfiguration.load(File)` liest mit `InputStreamReader(..., UTF_8)`, `FileConfiguration.save(File)` schreibt mit `OutputStreamWriter(..., UTF_8)`, `JavaPlugin.reloadConfig` und `getTextResource` lesen ebenfalls mit UTF_8, `JavaPlugin.saveResource` kopiert Bytes. `YamlConfiguration.loadFromString` komponiert über `UnicodeReader` mit den UTF-8-Bytes des Strings. Die `DumperOptions` von Bukkit setzen `allowUnicode` nicht, der SnakeYAML-Default ist `true`; ein Test belegt, dass `saveToString` "ᴀɪ" wörtlich schreibt und nicht als `\u`-Escape. Java 18+ hat ohnehin UTF-8 als Standard, die Dateien hängen also nicht an der Locale des Servers.
- Eigene Entscheidung: Unser eigener Code gibt den Zeichensatz trotzdem explizit an. `ConfigMigration` und `PluginState` lesen `config.yml` mit `Files.readString(path, UTF_8)` und `loadFromString` statt `YamlConfiguration.load(File)`/`loadConfiguration(File)`. Geschrieben wird schon seit fix-6 mit `Files.writeString(..., UTF_8)`.
- Eigene Entscheidung: `ChatService.DEFAULT_PUBLIC` (Rückfall bei ungültiger Vorlage) ist derselbe neue Text, ein Test vergleicht ihn mit dem Wert in der gebündelten `config.yml`.
- E2E: Das Skript startet den Server mit `LC_ALL=C.UTF-8` und `-Dstdout.encoding=UTF-8` und liest die Ausgabe als UTF-8, sonst käme das Zeichen in der Konsole als "?" an.

## fix-7 / Spec 6.4: Wiederholungsschutz (Entscheidung des Orchestrators, Umsetzung eigene Entscheidung)

- Zeilen mit höchstens 2 Wörtern (nach dem Normalisieren) lösen nie einen Retry aus. Ein Retry kommt nur, wenn eine Zeile mit 3 oder mehr Wörtern einer gemerkten entspricht.
- Antwortet der Retry mit `<<skip>>`, geht in jedem Modus die ursprüngliche Antwort raus. Das ersetzt die fix-6-Regel (CONTINUE: Skip, sonst `skip_outside_continue`).
- Eigene Entscheidung zum Request-Log: Der Retry bekommt das Ergebnis `skip` (Modus wie beim ersten Request), Kosten und Nutzung werden erfasst. Ein `skip` mit direkt davor stehendem `repeat` heißt also "Original gesendet". Der Fall zählt weder in `diagnostics.skip()` noch als Fehler in `/claudechat debug`, weil nichts übersprungen und nichts fehlgeschlagen ist.
- Zeilen werden erst beim tatsächlichen Senden gemerkt: `ReplyDispatcher.Reply` hat einen neuen Rückruf `onLineSent(index)`, den der Dispatcher nach `sender.send` pro Zeile aufruft (öffentlich und privat, Modell- und Poolzeilen, weiter in der Form vor dem Humanizer). Verworfene Zeilen (Shutdown, volle Warteschlange, Spieler bei Whisper offline) werden nicht gemerkt, Tippzeilen (droppable) nie. Das Merken in `replyInner` beim Einreihen entfällt.
- Eigene Entscheidung: `RecentLines.record` speichert weiter alle Zeilen (auch kurze), nur `repeats` überspringt Zeilen unter 3 Wörtern. So bleibt `MIN_WORDS` an einer Stelle änderbar.
- Das REFUSE/REDIRECT-Flag wird in `CONTINUE` verbraucht, sobald eine Antwort gesendet wird: nach dem Retry mit gesendeter Antwort und nach dem Senden des Originals (Skip, Fehler, leer, Refusal des Retry). Tests für beide Wege.

## fix-7 / Spec 11: Migration 4→5 (Entscheidung des Nutzers, Details des Orchestrators)

- Schritt 3→4 zielt jetzt auf `migration/v4/` (Kopie von Release 0.4.0, Commit 595aa30), Schritt 4→5 auf den mitgelieferten Default. Jede ältere Installation geht durch jeden Schritt mit eigener Sicherung (`bak-v1` bis `bak-v4`).
- `persona.md` wird immer ersetzt, die alte als `persona.md.bak-v4` gesichert (Entscheidung des Orchestrators: auch wenn sie noch der unveränderte v4-Default war; belegt: `.bak-v4.2` wie in fix-6), das Log nennt die Sicherung.
- `chat-format.public` wird immer durch den neuen Default ersetzt. Der alte Wert steht in `config.yml.bak-v4` (normale Schrittsicherung) und im Log: `chat-format.public replaced with the new default, old value: '...' (also in config.yml.bak-v4)`. Die Flüsterformate bleiben.
- Der Systemprompt wird nur ersetzt, wenn er noch dem v4-Default entspricht (das macht die allgemeine Regel, dann ist er der v5-Default). Ein eigener Prompt bleibt, das Log nennt in einer Zeile, dass der neue Default die Namenszeile geändert hat.
- Eigene Entscheidung: Die Warnung "eigene Persona behalten" aus einem früheren Schritt entfällt auch, wenn Schritt 4→5 die Datei ersetzt (die Meldung "persona.md replaced ..." zählt wie "persona.md was customized ...").
- Eigene Entscheidung: Ist der alte Wert von `chat-format.public` schon der neue Default, gibt es keine Logzeile.
- `knowledge.md`, `refusals.txt`, `redirects.txt` sind in v4 und v5 gleich: allgemeine Regel, nichts ändert sich.

## fix-8 / Spec 2.2 und 11: Chatformat nach LuckPerms-Vorbild, Migration 5→6 (Entscheidung des Nutzers, Details eigene Entscheidung)

- Das Format (`&8&l[&c&lᴀɪ&8&l] &7{name} &8» &f{message}`) ist Wunsch des Nutzers, gemessen am Screenshot eines LuckPerms-Rangs. Der Fallback `ChatService.DEFAULT_PUBLIC` ist identisch mit der `config.yml` (ein Test prüft das).
- `migration/v5/*` sind byteidentische Kopien aus Release 0.4.1 (`55c0186`). Schritt 4→5 zielt jetzt auf `migration/v5/` statt auf den mitgelieferten Default, damit ältere Installationen jede Stufe mit eigener Sicherung durchlaufen.
- Schritt 5→6 nutzt die allgemeine Regel (unveränderter Default wird ersetzt, eigener Wert bleibt); der Hook fügt nur die beiden Logzeilen hinzu. Ein eigenes Format wird nie überschrieben.
- Kette ab 4: Schritt 4→5 setzt immer den 0.4.1-Default, Schritt 5→6 hebt ihn an. Damit das Log nicht widersprüchlich ist (zwei „replaced“-Zeilen, die erste mit einem Wert, der nie bleibt), fasst `ConfigMigration.migrate` beide Zeilen zu einer zusammen: neuer Wert plus der Wert vor Schritt 4→5 und die Sicherung `config.yml.bak-v4`. „customized, kept“ erscheint dort nie.

## lock / Spec 9, 10, 11: globale Sperre (Entscheidung des Orchestrators, Umsetzung eigene Entscheidung)

- Wunsch des Nutzers: ein Befehl, der Claude für alle Spieler sperrt, und einer, der nur Spieler sperrt, aber nicht die LuckPerms-Gruppe `admin`; die ausgenommenen Gruppen stehen in der Config.
- **Entscheidung des Orchestrators:** `/claudechat lock all` (alle, Admins auch), `/claudechat lock players` (alle außer Mitglieder der Gruppen aus `lock.exempt-groups`, Default `["admin"]`), `/claudechat unlock`, jeweils `claudechat.admin`. `lock` bei laufender Sperre wechselt den Modus. `status` zeigt den Zustand. Namen werden kleingeschrieben verglichen. Neue Meldung `messages.locked` ("Claude ist gerade gesperrt.", grau). Gesperrte verhalten sich wie bei `/claudechat block`: Chat-Trigger und `CONTINUE` still ignoriert (Fenster bleibt offen, gesammelte Nachrichten werden verworfen), `/msg` und `/r` bekommen die graue Zeile. Laufende Anfragen enden normal. Admin-Befehle laufen weiter. Einzelsperre und globale Sperre sind unabhängig, jede sperrt.
- **Entscheidung des Orchestrators:** Mitgliedschaft ist `player.hasPermission("group." + name)` (das LuckPerms-Entwickler-Wiki empfiehlt diese Prüfung), keine Abhängigkeit zu LuckPerms, Main-Thread. Ob geerbte Gruppen zählen, ist nicht belegt und steht im TESTPLAN.
- **Entscheidung des Orchestrators:** Migration 6→7 mit `migration/v6/*` als byteidentische Kopien aus Release 0.4.2 (`c32f640`), Schritt 5→6 zielt auf `migration/v6/`, Schritt 6→7 nutzt die allgemeine Regel. `config-version: 7`.
- Eigene Entscheidung: Die Prüfung steht hinter `ChatHost.isInGroup(UUID, String)` (Default-Methode, ruft `hasPermission("group." + name)`), damit die Tests Mitgliedschaft ohne Bukkit faken. Der Modus lebt als `LockMode` im `MemoryService` (RAM, `volatile`, Lesen auf dem Main-Thread ohne Datenbank).
- Eigene Entscheidung zur Speicherung: neue Tabelle `settings (key, value)` in `history.db`, Schlüssel `lock`, Werte `OFF`, `ALL`, `PLAYERS`. Geladen beim Start (`loadLock`, neben `loadBlocked`), geschrieben bei jedem Befehl. `/claudechat reload` rührt den Zustand nicht an (er steht nicht in der Config), ein unbekannter oder fehlender Wert heißt `OFF`. Die Ausnahmegruppen stehen dagegen in der Config und gelten nach `reload` sofort, sie werden bei jeder Prüfung gelesen.
- Eigene Entscheidung zur Reihenfolge: Einzelsperre und `claudechat.use` zuerst, dann die globale Sperre, dann Cooldown. Wer beides hat, bekommt bei `/msg` `messages.blocked`. In `startFollowUp` steht die Sperre neben der Einzelsperre.
- Eigene Entscheidung: Ein simulierter Name ohne echten Spieler hat keine Berechtigungen außer `claudechat.use`, ist also in keiner Gruppe und unter `lock players` nie ausgenommen. Das E2E nutzt das (kein Admin-Fall im E2E, der ist im TESTPLAN).
- Eigene Entscheidung: Die Bestätigung an den Absender ist fester deutscher Text ("Claude ist jetzt gesperrt: alle gesperrt außer Gruppen: admin." / "Claude ist wieder entsperrt."), nicht konfigurierbar, wie bei `block`. Das Log bekommt eine englische Zeile ("Lock set to players by <Absender>.").


## fix-9 / Spec 2.2: Öffentliche Zeilen direkt an alle Spieler (Entscheidung des Orchestrators)

- Ursache: `BukkitChatHost.broadcast` rief `Bukkit.broadcast(Component)` auf. Dessen Standardimplementierung ist `broadcast(message, "bukkit.broadcast.user")`, CraftServer sendet dann nur an Berechtigungsabonnenten, die `bukkit.broadcast.user` haben (nach einem `BroadcastMessageEvent`). Spieler ohne diese Bukkit-Standardberechtigung (zum Beispiel LuckPerms ohne Bukkit-Defaults oder ein negierter Knoten) sahen Claudes Zeilen nie, Ops schon. Das E2E sah nur die Konsole, die die Berechtigung immer hat.
- Entscheidung: Öffentliche Zeilen gehen direkt an `Bukkit.getOnlinePlayers()` und den Konsolen-Sender, ohne Berechtigungsfilter und ohne `BroadcastMessageEvent` (ein Plugin, das das Event abbricht, hätte denselben Effekt). Systemmeldungen und Flüstern bleiben privat. Weitere `broadcast`-Aufrufe gibt es im Code nicht.
- Eigene Entscheidung: `BukkitChatHost` bekommt zum Testen zwei Lieferanten (Spieler, Konsole) als paketprivaten Konstruktor.
