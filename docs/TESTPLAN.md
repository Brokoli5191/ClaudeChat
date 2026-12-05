# ClaudeChat test plan

Checks that need a real Minecraft client or a live server. Tick them manually. Each phase adds its items below.

## Phase 1: Grundgerüst
- [ ] Server start on the real server (Nitrado/Paper 26.3) shows "Enabling ClaudeChat" and no stack trace.
- [ ] Without `ANTHROPIC_API_KEY` and without `plugins/ClaudeChat/api-key.txt`, the log shows one clear error about the missing key.
- [ ] With the key in `plugins/ClaudeChat/api-key.txt`, the log reports the key source (not the key itself).
- [ ] `plugins/ClaudeChat/` contains `config.yml`, `persona.md`, `knowledge.md`, `refusals.txt`, `redirects.txt` after the first start and they are not overwritten on restart.

## Phase 2: Trigger
## Phase 3: Ausgabe
## Phase 4: API
## Phase 5: Gedächtnis
## Phase 6: Laune und Ereignisse
## Phase 7: Limits
## Phase 8: Commands und Websuche
## Phase 9: Robustheit
