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

