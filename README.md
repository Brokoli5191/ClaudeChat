# ClaudeChat

Paper-Plugin, das Claude als genervten Mitspieler in den Serverchat holt. Angesprochen wird Claude mit dem Wort "claude" in einer Chatnachricht oder per `/msg Claude`. Die Antworten kommen von der Anthropic Messages API. Zufällige Ablehnungen, Weiterverweise ("frag joe"), Tippfehler und das Aufteilen in mehrere Nachrichten macht das Plugin selbst.

## Voraussetzungen

- Paper 26.3 (nur darauf getestet, siehe "Getestet" unten)
- Java 25
- Internet beim ersten Start: Paper lädt dabei den SQLite-Treiber (sqlite-jdbc) von Maven Central. Danach läuft er aus dem Cache.
- Ein Anthropic-API-Key mit Guthaben

## Getestet

Getestet ist ausschließlich Paper 26.3. Folgendes ist **nicht getestet**, es kann funktionieren, ist aber nicht geprüft:

- Purpur (und andere Paper-Forks)
- LuckPerms
- LPC (LuckPerms Chat)
- FreedomChat

## Installation

1. `ClaudeChat-<version>.jar` in den Ordner `plugins/` legen.
2. Server starten. Das Plugin legt `plugins/ClaudeChat/` an, mit `config.yml`, `persona.md`, `knowledge.md`, `refusals.txt`, `redirects.txt` und einer `api-key.txt`, die nur eine Kommentarzeile enthält. Im Log steht einmal, dass noch kein Key da ist.
3. Den Key in `plugins/ClaudeChat/api-key.txt` eintragen, in eine eigene Zeile unter dem Kommentar. Alternativ die Umgebungsvariable `ANTHROPIC_API_KEY` setzen, sie hat Vorrang.
4. `/claudechat reload` ausführen (Konsole oder Op). Das Log meldet, woher der Key kommt. Ein Neustart ist nicht nötig.
5. Optional: Das Chatformat anpassen (siehe unten) und `knowledge.md` füllen.

Zum Testen in den Chat schreiben: `claude wie bekomm ich netherite`. Mit `/claudechat status` sieht man Key, Modell, Websuche und das Budget von heute.

## Optional: Chatformat wie bei LuckPerms Chat (LPC)

LPC formatiert nur Nachrichten echter Spieler, Claudes Zeilen baut das Plugin deshalb selbst. In `config.yml` steht das Format unter `chat-format.public`. Die Syntax ist an LPC angelehnt (nicht mit LPC selbst getestet), ein vorhandenes Format lässt sich also meist hinüberkopieren:

- Farbcodes `&0` bis `&f`, Formatcodes `&k &l &m &n &o &r`
- Hex-Farben als `&#RRGGBB`
- MiniMessage-Tags wie `<red>` oder `<gradient:...>`
- Platzhalter `{name}` und `{message}`

Default: `&8&l[&c&lᴀɪ&8&l] &7{name} &8» &f{message}` ("ᴀɪ" sind die Kapitälchen U+1D00 und U+026A, die Datei ist UTF-8). Mit `chat-format.whisper-incoming` und `chat-format.whisper-outgoing` lässt sich auch das Flüsterformat ändern. Leer heißt Vanilla. Nach der Änderung `/claudechat reload`.

## Optional: Serverwissen in `knowledge.md`

Das Modell kennt nur seine Trainingsdaten. Was Claude über euren Server wissen soll, kommt als normaler Text in `plugins/ClaudeChat/knowledge.md`: Regeln, Koordinaten von Warps, Plugins, Spielernamen und wer wer ist. Der Text wird bei jeder Anfrage mitgeschickt. Je länger, desto teurer, ab 20 KB (zusammen mit `persona.md`) warnt das Plugin im Log.

`persona.md` beschreibt Persönlichkeit und Schreibstil. `refusals.txt` und `redirects.txt` sind die Pools für lokale Ablehnungen und Weiterverweise, eine Zeile pro Eintrag, `|` trennt mehrere Chatnachrichten. Alle vier Dateien werden mit `/claudechat reload` neu gelesen.

## Update von einer älteren Version (0.1.x, 0.2.x)

Beim ersten Start mit der neuen Version aktualisiert das Plugin die Dateien in `plugins/ClaudeChat/` selbst (0.1.x geht in einem Start durch beide Stufen, 0.2.x auf 0.3.0 braucht nur die zweite):

- `config.yml` bekommt die neuen Standardwerte (neuer Systemprompt, weniger Tippfehler, Gesprächsfenster und so weiter). Was du selbst geändert hast, zum Beispiel das Chatformat, bleibt. Die alte Datei liegt vorher als Sicherung daneben (`config.yml.bak-v1` bzw. `config.yml.bak-v2`). Seit 0.3.0 bekommt auch der Systemprompt den neuen Standardtext, wenn du ihn nicht geändert hast. Entfernte Schlüssel fallen weg.
- `persona.md` wird durch die neue ersetzt, wenn du sie nie geändert hast. Hast du sie angepasst, bleibt deine Fassung und im Log steht eine Warnung. Die neue Standard-Persona liegt dann nur im Jar, du kannst sie dir von dort holen.
- Seit 0.4.1 (Stufe 4 auf 5) wird `persona.md` immer durch die neue Fassung ersetzt, die alte liegt als `persona.md.bak-v4` daneben. `chat-format.public` bekommt immer den neuen Standard, dein alter Wert steht in `config.yml.bak-v4` und im Log. Ein eigener Systemprompt bleibt.
- Seit 0.4.2 (Stufe 5 auf 6) hat `chat-format.public` den Standard `&8&l[&c&lᴀɪ&8&l] &7{name} &8» &f{message}`. Hast du das Format noch auf dem Stand von 0.4.1 (`&c&l[ᴀɪ] &7{name} &7» &f{message}`), wird es ersetzt, ein eigenes Format bleibt (das Log sagt es). Die alte Datei liegt als `config.yml.bak-v5` daneben.
- Im Log steht einmal eine kurze Zusammenfassung, was passiert ist. Bei jedem weiteren Start oder `/claudechat reload` passiert nichts mehr.

## Befehle

| Befehl | Recht | Funktion |
|---|---|---|
| `/claudechat status` | `claudechat.use` | Key, Modell, API-Status, Budget heute, Sperre |
| `/claudechat reset` | `claudechat.use` | eigenen Verlauf löschen |
| `/claudechat usage` | `claudechat.use` | eigene Anfragen und Token |
| `/claudechat usage all` | `claudechat.admin` | Kosten pro Spieler |
| `/claudechat reset <Spieler>` | `claudechat.admin` | Verlauf eines Spielers löschen |
| `/claudechat block <Spieler>`, `unblock` | `claudechat.admin` | Spieler sperren |
| `/claudechat lock all` | `claudechat.admin` | Claude für alle sperren, auch für Admins |
| `/claudechat lock players` | `claudechat.admin` | Claude für alle sperren außer Mitglieder der Gruppen aus `lock.exempt-groups` (Standard `admin`, LuckPerms-Gruppennamen) |
| `/claudechat unlock` | `claudechat.admin` | Sperre aufheben (die Sperre bleibt über Neustart und Reload bestehen) |
| `/claudechat mood` | `claudechat.admin` | Laune-Zustände und Zähler |
| `/claudechat reload` | `claudechat.admin` | config, Texte und Key neu laden |
| `/claudechat debug` | `claudechat.admin` | in-flight, Auslastung, Fehler, Latenz |

`claudechat.admin` und `claudechat.bypass.cooldown` gelten standardmäßig nur für Ops.

## Kosten

Pro Tag sind standardmäßig 3 USD erlaubt (`limits.daily-budget-usd`, Reset um Mitternacht in `Europe/Vienna`). Ist das Budget aufgebraucht, antwortet Claude nicht mehr, und online-Admins bekommen einmal eine Meldung. Die Preise stehen in `config.yml` unter `pricing:`. Fehlt dort einer, sperrt das Plugin alle Anfragen.

Standardmodell ist `claude-sonnet-5-5` (2 USD Eingabe und 10 USD Ausgabe pro Million Token, Preise in `pricing:`). Eine günstigere Alternative ist `claude-haiku-5-5` (0,10 und 0,50 USD): In der `config.yml` steht direkt unter `model:` ein auskommentierter Block mit Modell und Preisen, der zum Aktivieren die `model:`-Zeile und den `pricing:`-Block ersetzt. Das Plugin schaltet Thinking aus (`between_tools` bei Sonnet 5.5, `disabled` bei allen anderen Modellen), `effort` bleibt `low`.
Hat eine Antwort einen früheren Satz mit mindestens 3 Wörtern wörtlich wiederholt, fragt das Plugin einmal erneut an. Das kostet dann eine zweite Anfrage. Antwortet die zweite mit `<<skip>>` oder scheitert, geht die erste Antwort raus. Kurze Zeilen wie "jo" lösen nie eine zweite Anfrage aus.

Die Websuche kostet extra (10 USD pro 1000 Suchen) und lässt sich mit `web-search.enabled: false` abschalten.

## Daten

Der private Verlauf (letzte 10 Paare pro Spieler), die Sperrliste und das Request-Log liegen in `plugins/ClaudeChat/history.db` (SQLite). Das Request-Log enthält pro Anfrage Zeit, Spieler, Kanal, Modus, Text, Token, Kosten und das Ergebnis (`outcome`: `ok`, `local`, `api_refusal`, `role_break`, `repeat` (die Antwort wiederholte eine frühere, es folgte eine zweite Anfrage, deren Ergebnis eine eigene Zeile bekommt, bei `<<skip>>` ist es `skip`) oder `error_<Art>`). Es wird nach 30 Tagen gekürzt. Spielernachrichten gehen unverändert an die API.

## Bauen

```
./gradlew build
```

Das Jar liegt danach in `build/libs/`. Ein Testserver startet mit `./gradlew runServer`. Die automatische Prüfung gegen einen Mock der API (`python3 tools/e2e/run_e2e.py`) ist in `docs/TESTPLAN.md` beschrieben.
