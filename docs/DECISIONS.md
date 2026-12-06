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
