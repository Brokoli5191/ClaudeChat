#!/usr/bin/env python3
"""End-to-end check against the real test server (not part of ./gradlew build).

Starts ./gradlew runServer twice, with api.base-url pointing at a local mock of the Anthropic API
(tools/e2e/mock_anthropic.py) and a dummy key in plugins/ClaudeChat/api-key.txt. Drives the plugin
through the console command  /claudechat simulate <name> <public|private> <text>  and checks the
log, the request bodies seen by the mock, the delayed multi-line output, history.db after the
restart and /claudechat reload with a new key.

Usage (from the repo root):  python3 tools/e2e/run_e2e.py
Standalone mode for a released jar (fresh Paper dir with paper.jar-style server jar and the plugin jar in
plugins/, nothing from the build is used):
  python3 tools/e2e/run_e2e.py --server-dir DIR [--server-jar paper.jar]
DIR/plugins/ClaudeChat is reset, the server is started with  java -jar <server-jar> nogui  inside DIR.
Never sets ANTHROPIC_API_KEY. Needs JDK 25 and network access for Gradle and the Paper download
(cached in run/ after the first run). Takes about 3 to 4 minutes. Exit code 0 means all checks passed.
"""
import json
import os
import re
import argparse
import shutil
import sqlite3
import subprocess
import sys
import threading
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import mock_anthropic  # noqa: E402

ROOT = HERE.parent.parent
RUN = ROOT / "run"
PLUGIN_DIR = RUN / "plugins" / "ClaudeChat"
STANDALONE_JAR = None  # set by --server-dir
BUNDLED_CONFIG = ROOT / "src" / "main" / "resources" / "config.yml"
DUMMY_KEY_ONE = "sk-test-ONE"
DUMMY_KEY_TWO = "sk-test-TWO"
DUMMY_KEY_BAD = "sk-test-BAD"

results = []
ANSI = re.compile(r"\x1b\[[0-9;]*[A-Za-z]")
# The public chat format (fix-7): "[ᴀɪ] Claude » message", the badge is U+1D00 U+026A.
BADGE = "[\u1d00\u026a]"
PREFIX = BADGE + " Claude \u00bb "
CLAUDE = "Claude \u00bb "


def check(name, ok, detail=""):
    results.append((name, bool(ok), detail))
    print(("PASS  " if ok else "FAIL  ") + name + (("  [" + detail + "]") if detail and not ok else ""), flush=True)


class Server:
    """A runServer process. Collects stdout lines with the time they arrived."""

    def __init__(self, label):
        self.logfile = open(RUN / ("e2e-%s.log" % label.replace(" ", "-")), "w", encoding="utf-8")
        env = {k: v for k, v in os.environ.items() if k != "ANTHROPIC_API_KEY"}
        # The console log carries the badge: make the server's stdout UTF-8 whatever the locale is.
        env["LC_ALL"] = "C.UTF-8"
        env["JAVA_TOOL_OPTIONS"] = (env.get("JAVA_TOOL_OPTIONS", "") + " -Dstdout.encoding=UTF-8 -Dfile.encoding=UTF-8").strip()
        if STANDALONE_JAR is not None:
            cmd, cwd = [str(Path(os.environ.get("JAVA_HOME", "/usr/lib/jvm/java-25-openjdk-amd64")) / "bin" / "java"),
                        "-jar", str(STANDALONE_JAR), "nogui"], RUN
        else:
            cmd, cwd = ["./gradlew", "runServer", "--console=plain", "-q"], ROOT
        self.proc = subprocess.Popen(
            cmd,
            cwd=cwd,
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
            encoding="utf-8",
            errors="replace",
            bufsize=1,
            env=env,
        )
        self.lines = []  # (monotonic time, text)
        self.cond = threading.Condition()
        threading.Thread(target=self._read, daemon=True).start()

    def _read(self):
        for line in self.proc.stdout:
            self.logfile.write(line)
            self.logfile.flush()
            line = ANSI.sub("", line)
            with self.cond:
                self.lines.append((time.monotonic(), line.rstrip("\n")))
                self.cond.notify_all()

    def mark(self):
        with self.cond:
            return len(self.lines)

    def wait_for(self, pattern, since=0, timeout=60):
        rx = re.compile(pattern)
        end = time.monotonic() + timeout
        with self.cond:
            while True:
                for i in range(since, len(self.lines)):
                    if rx.search(self.lines[i][1]):
                        return self.lines[i]
                left = end - time.monotonic()
                if left <= 0:
                    return None
                self.cond.wait(left)

    def after(self, since):
        with self.cond:
            return list(self.lines[since:])

    def cmd(self, text):
        self.proc.stdin.write(text + "\n")
        self.proc.stdin.flush()

    def stop(self):
        try:
            self.cmd("stop")
            self.proc.wait(timeout=60)
        except Exception:
            self.proc.kill()


def write_config(mock_port, **chances):
    """Writes config.yml from the bundled one with test values. Keys: refuse, redirect, derail."""
    text = BUNDLED_CONFIG.read_text(encoding="utf-8")

    def sub(pattern, repl):
        nonlocal text
        new, n = re.subn(pattern, repl, text, count=1, flags=re.M)
        assert n == 1, pattern
        text = new

    sub(r'base-url: "https://api.anthropic.com"', 'base-url: "http://127.0.0.1:%d"' % mock_port)
    sub(r"refuse-chance: 0.10", "refuse-chance: %s" % chances.get("refuse", 0.0))
    sub(r"derail-chance: 0.05", "derail-chance: %s" % chances.get("derail", 0.0))
    sub(r"^  chance: 0.10", "  chance: %s" % chances.get("redirect", 0.0))
    sub(r'player: "_Sanax"', 'player: "Joey"')
    sub(r"cooldown-seconds: 5", "cooldown-seconds: 0")
    sub(r"typo-chance: 0.04", "typo-chance: 0.0")
    PLUGIN_DIR.mkdir(parents=True, exist_ok=True)
    (PLUGIN_DIR / "config.yml").write_text(text, encoding="utf-8")


def prepare_dirs():
    if PLUGIN_DIR.exists():
        shutil.rmtree(PLUGIN_DIR)
    PLUGIN_DIR.mkdir(parents=True)
    # A history.db from before the outcome column existed: must be migrated in place.
    db = sqlite3.connect(PLUGIN_DIR / "history.db")
    db.execute(
        "CREATE TABLE request_log (id INTEGER PRIMARY KEY AUTOINCREMENT, ts INTEGER NOT NULL,"
        " uuid TEXT NOT NULL, name TEXT NOT NULL, channel TEXT NOT NULL, mode TEXT NOT NULL,"
        " request TEXT NOT NULL, input_tokens INTEGER NOT NULL DEFAULT 0,"
        " output_tokens INTEGER NOT NULL DEFAULT 0, cache_read_tokens INTEGER NOT NULL DEFAULT 0,"
        " cache_write_tokens INTEGER NOT NULL DEFAULT 0, web_searches INTEGER NOT NULL DEFAULT 0,"
        " cost_usd REAL NOT NULL DEFAULT 0)"
    )
    db.execute(
        "INSERT INTO request_log (ts, uuid, name, channel, mode, request) VALUES"
        " (%d, 'legacy', 'Old', 'PUBLIC', 'ANSWER', 'legacy row')" % int(time.time() * 1000)
    )
    db.commit()
    db.close()
    (RUN / "eula.txt").write_text("eula=true\n")


def boot(server_log_name):
    srv = Server(server_log_name)
    done = srv.wait_for(r"Done \(", timeout=240)
    check("%s: server reached 'Done ('" % server_log_name, done is not None)
    return srv


def wait_idle(srv, timeout=30):
    """Waits until no reply is being typed out any more (/claudechat debug shows In-flight: 0).

    A request sent while the previous multi-line reply still holds the player's in-flight slot would
    only get a "still typing" line and never reach the API.
    """
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        since = srv.mark()
        srv.cmd("claudechat debug")
        hit = srv.wait_for(r"In-flight: \d+", since=since, timeout=5)
        if hit is not None and re.search(r"In-flight: 0\b", hit[1]):
            return True
        time.sleep(0.3)
    return False


def say(srv, name, channel, text, expect=None, timeout=15, settle=0.0):
    """Runs simulate and returns the console lines that followed (waits for `expect`).

    Waits for an idle server first, and only looks at output that appears after the command.
    """
    if not wait_idle(srv):
        check("server idle before '%s'" % text, False)
    since = srv.mark()
    srv.cmd("claudechat simulate %s %s %s" % (name, channel, text))
    if expect:
        srv.wait_for(expect, since=since, timeout=timeout)
    if settle:
        time.sleep(settle)
    return since, srv.after(since)


def reload_cfg(srv):
    since = srv.mark()
    srv.cmd("claudechat reload")
    hit = srv.wait_for(r"neu geladen|Reload fehlgeschlagen|Reload läuft", since=since, timeout=20)
    return since, hit


def main():
    global RUN, PLUGIN_DIR, STANDALONE_JAR
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--server-dir", help="standalone mode: run a server jar in this existing directory instead of ./gradlew runServer")
    ap.add_argument("--server-jar", default="paper.jar", help="server jar inside --server-dir (default paper.jar)")
    args = ap.parse_args()
    if args.server_dir:
        RUN = Path(args.server_dir).resolve()
        STANDALONE_JAR = RUN / args.server_jar
        PLUGIN_DIR = RUN / "plugins" / "ClaudeChat"
        if not STANDALONE_JAR.is_file() or not list((RUN / "plugins").glob("*.jar")):
            print("need %s and a plugin jar in %s" % (STANDALONE_JAR, RUN / "plugins"))
            return 2
        print("standalone: %s, plugins: %s" % (STANDALONE_JAR.name, [j.name for j in (RUN / "plugins").glob("*.jar")]))
    server, state, port = mock_anthropic.start(0)
    print("mock Anthropic API on 127.0.0.1:%d" % port)
    prepare_dirs()
    write_config(port)
    # Boot 1 creates config.yml etc. if missing. We wrote config.yml up front, so the other
    # resource files and api-key.txt are created by the plugin itself.
    srv = boot("boot 1")
    log_text = "\n".join(l for _, l in srv.after(0))

    # ---- first start ------------------------------------------------------------------------
    key_file = PLUGIN_DIR / "api-key.txt"
    check("first start creates api-key.txt", key_file.exists())
    content = key_file.read_text(encoding="utf-8") if key_file.exists() else ""
    check(
        "api-key.txt holds only one comment line",
        len([l for l in content.splitlines() if l.strip()]) == 1 and content.lstrip().startswith("#"),
        repr(content),
    )
    check("log: key file created hint", "Created plugins/ClaudeChat/api-key.txt" in log_text)
    check("log: one clear missing-key error", len(re.findall(r"No Anthropic API key found", log_text)) == 1)
    check("log: no stack trace mentioning brokoli5191", "brokoli5191" not in "\n".join(
        l for l in log_text.splitlines() if re.search(r"\tat |Exception", l)))
    for name in ["persona.md", "knowledge.md", "refusals.txt", "redirects.txt"]:
        check("first start creates %s" % name, (PLUGIN_DIR / name).exists())

    # In-place migration of the legacy request_log.
    srv.cmd("claudechat status")
    _, status_lines = say(srv, "Max", "public", "claude wie bekomm ich netherite", expect=r"offline")
    check(
        "no key: requester gets the grey offline notice, no API call",
        any("Claude ist gerade offline." in l for _, l in status_lines) and not state.snapshot(),
    )

    # ---- key via file + reload (no restart) ---------------------------------------------------
    key_file.write_text("# kommentar\n" + DUMMY_KEY_ONE + "\n", encoding="utf-8")
    since, hit = reload_cfg(srv)
    check("reload reports success", hit is not None and "neu geladen" in hit[1], str(hit))
    check("reload picks up the key", srv.wait_for(r"API key loaded from FILE", since=since, timeout=5) is not None)

    # ---- ANSWER with a multi-line, delayed reply ----------------------------------------------
    n0 = len(state.snapshot())
    since, lines = say(srv, "Max", "public", "claude wie bekomm ich netherite", expect=r"Claude \u00bb nervst", settle=0.3)
    reqs = state.snapshot()[n0:]
    check("ANSWER: exactly one request reached the mock", len(reqs) == 1, str(len(reqs)))
    if reqs:
        r = reqs[0]
        b = r["body"]
        h = r["headers"]
        check("body: model claude-sonnet-5-5", b.get("model") == "claude-sonnet-5-5", str(b.get("model")))
        check("body: thinking between_tools", b.get("thinking") == {"type": "between_tools"}, str(b.get("thinking")))
        check("body: output_config.effort low", b.get("output_config") == {"effort": "low"}, str(b.get("output_config")))
        check("body: no temperature/top_p/top_k", not any(k in b for k in ("temperature", "top_p", "top_k")))
        check("body: max_tokens 1024", b.get("max_tokens") == 1024)
        check("body: metadata.user_id is a sha256 hex", re.fullmatch(r"[0-9a-f]{64}", (b.get("metadata") or {}).get("user_id", "")) is not None)
        sysblock = (b.get("system") or [{}])[0]
        check("body: system block has cache_control ephemeral", sysblock.get("cache_control") == {"type": "ephemeral"})
        check("body: system prompt has persona and server version", "# Persona" in sysblock.get("text", "") and "26.3" in sysblock.get("text", ""))
        tools = b.get("tools") or []
        check("body: web_search tool (max_uses 2)", len(tools) == 1 and tools[0].get("name") == "web_search" and tools[0].get("max_uses") == 2, str(tools))
        msgs = b.get("messages") or []
        check("body: last message is a user turn in ANSWER mode",
              msgs and msgs[-1]["role"] == "user" and msgs[-1]["content"].startswith("[mode: ANSWER]") and "[message from Max]\nclaude wie bekomm ich netherite" in msgs[-1]["content"],
              str(msgs[-1:] ))
        check("headers: x-api-key is the file key, anthropic-version 2023-06-01",
              h.get("x-api-key") == DUMMY_KEY_ONE and h.get("anthropic-version") == "2023-06-01", str(h.get("x-api-key")))
        check("request path /v1/messages", r["path"] == "/v1/messages")
    out = [(t, re.sub(r"^.*?Claude \u00bb ", "", l)) for t, l in lines if PREFIX in l or re.search(r"\]: " + re.escape(PREFIX), l)]
    # The mock sends "claude: auf höhe 15 im nether" and "nervst": the model prefix is stripped, and
    # max-lines is 2.
    check("output: two lines in order, the model's 'claude:' prefix is stripped", [x for _, x in out] == ["auf höhe 15 im nether", "nervst"], str(out))
    check("output: never a doubled 'Claude » claude:'", not any(re.search(r"Claude \u00bb claude:", l, re.I) for _, l in lines))
    if len(out) == 2:
        gap = out[1][0] - out[0][0]
        # "nervst" (6 chars): 500 + 40 * 6 = 740 ms. Allow tick and I/O jitter.
        check("output: line 2 delayed about 0.74 s (%.2f s)" % gap, 0.55 <= gap <= 1.5)
    check("output: lines carry the public chat format", any(PREFIX in l for _, l in lines))

    # ---- private channel ----------------------------------------------------------------------
    since, lines = say(srv, "Max", "private", "claude hi", expect=r"nervst", settle=0.3)
    text = "\n".join(l for _, l in lines)
    check("private: whisper echo and reply (vanilla format)", "whisper" in text.lower() and "claude hi" in text and "nervst" in text, text[-300:])

    # ---- mood: REFUSE, then an answer without rolling ------------------------------------------
    write_config(port, refuse=1.0)
    reload_cfg(srv)
    n0 = len(state.snapshot())
    _, lines = say(srv, "Max", "public", "claude was ist ein ghast", expect=r"Claude \u00bb .+", settle=0.5)
    check("REFUSE: no API call", len(state.snapshot()) == n0)
    check("REFUSE: a line from refusals.txt reached the chat", any(PREFIX in l for _, l in lines))
    # refuse-chance is still 1.0: if the next request were rolled it would be refused again.
    n0 = len(state.snapshot())
    say(srv, "Max", "public", "claude bitte", expect=r"Claude \u00bb nervst", settle=0.5)
    new = state.snapshot()[n0:]
    content = new[0]["body"]["messages"][-1]["content"] if new else ""
    check("after REFUSE the next request is ANSWER without rolling (API call, no begging)",
          len(new) == 1 and content.startswith("[mode: ANSWER]") and "original question" not in content, content[:80])
    last_msgs = new[0]["body"]["messages"] if new else []
    check("after REFUSE the refusal pair is in the history",
          len(last_msgs) >= 3 and last_msgs[-3]["content"] == "claude was ist ein ghast" and last_msgs[-2]["role"] == "assistant",
          str(last_msgs[-3:]))
    n0 = len(state.snapshot())
    say(srv, "Max", "public", "claude und noch eine frage", expect=r"Claude \u00bb nervst", settle=0.5)
    new = state.snapshot()[n0:]
    check("refuse cooldown: no second refuse right after the first, although refuse-chance is 1.0",
          len(new) == 1 and new[0]["body"]["messages"][-1]["content"].startswith("[mode: ANSWER]"))
    write_config(port)
    reload_cfg(srv)

    # ---- mood: DERAIL, REDIRECT + follow-up ----------------------------------------------------
    write_config(port, derail=1.0)
    reload_cfg(srv)
    n0 = len(state.snapshot())
    say(srv, "Anna", "public", "claude was ist redstone", expect=r"neue video", settle=0.5)
    new = state.snapshot()[n0:]
    check("DERAIL: request sent in DERAIL mode", len(new) == 1 and "[mode: DERAIL]" in new[0]["body"]["messages"][-1]["content"])
    write_config(port)
    reload_cfg(srv)
    say(srv, "Joey", "public", "claude hallo", expect=r"nervst", settle=0.3)
    write_config(port, redirect=1.0)
    reload_cfg(srv)
    n0 = len(state.snapshot())
    _, lines = say(srv, "Anna", "public", "claude wie baut man einen portal", expect=r"Claude \u00bb .*(joe|sanax)", settle=0.5)
    redirect_lines = [l for _, l in lines if PREFIX in l]
    check("REDIRECT: a line naming joe or sanax, no API call",
          len(state.snapshot()) == n0 and any(re.search(r"joe|sanax", l) for l in redirect_lines), str(redirect_lines))
    write_config(port)
    reload_cfg(srv)
    n0 = len(state.snapshot())
    say(srv, "Anna", "public", "claude ernsthaft jetzt", expect=r"nervst", settle=0.3)
    new = state.snapshot()[n0:]
    last_msgs = new[0]["body"]["messages"] if new else []
    check("REDIRECT follow-up: ANSWER with the redirect pair in the history",
          new and last_msgs[-1]["content"].startswith("[mode: ANSWER]")
          and last_msgs[-2]["role"] == "assistant" and re.search(r"joe|sanax", last_msgs[-2]["content"]),
          str(last_msgs[-3:]))

    # ---- conversation window: triggered message, a skip, a question, two skips ------------------
    n0 = len(state.snapshot())
    say(srv, "Eva", "public", "claude wie funktioniert ein nether portal", expect=r"Claude \u00bb nervst", settle=0.5)
    check("window: the triggered message was a normal request", len(state.snapshot()) == n0 + 1)
    # Follow-up 1: "krass" is not meant for Claude, the mock answers <<skip>>. The window stays open.
    n0 = len(state.snapshot())
    since, lines = say(srv, "Eva", "public", "krass", settle=3.0)
    new = state.snapshot()[n0:]
    check("skip: 'krass' reached the mock in mode CONTINUE",
          len(new) == 1 and new[0]["body"]["messages"][-1]["content"].startswith("[mode: CONTINUE]"))
    check("skip: nothing is sent, and the tag never reaches the chat",
          not any(PREFIX.strip() in l or "<<" in l for _, l in lines), str([l for _, l in lines][-3:]))
    # Follow-up 2: the question right after the skip is still answered (mode CONTINUE).
    n0 = len(state.snapshot())
    since, lines = say(srv, "Eva", "public", "und wie lange dauert das", expect=r"Claude \u00bb nervst", settle=0.5)
    new = state.snapshot()[n0:]
    content = new[0]["body"]["messages"][-1]["content"] if new else ""
    check("CONTINUE: the question after a skip reached the mock in mode CONTINUE",
          len(new) == 1 and content.startswith("[mode: CONTINUE]") and "[message from Eva]\nund wie lange dauert das" in content,
          content[:120])
    msgs = new[0]["body"]["messages"] if new else []
    check("CONTINUE: the previous exchange comes through the history, the skip left no pair",
          len(msgs) >= 3 and msgs[-3]["content"] == "claude wie funktioniert ein nether portal" and msgs[-2]["role"] == "assistant",
          str(msgs[-3:]))
    check("CONTINUE: the answer is in the chat log", any(PREFIX + "nervst" in l for _, l in lines))
    since = srv.mark()
    srv.cmd("claudechat mood")
    srv.wait_for(r"Rollenausf", since=since, timeout=10)
    mood_text = "\n".join(l for _, l in srv.after(since))
    check("mood: shows an open window, the skip counted as a turn",
          re.search(r"Offene Gesprächsfenster: [1-9]", mood_text) and re.search(r": Zug 2 von 8, noch \d+ s", mood_text), mood_text[-500:])
    # A question typed while the (slow) "krass" request is in flight is collected and then sent as one
    # CONTINUE request (fix-5).
    n0 = len(state.snapshot())
    since = srv.mark()
    srv.cmd("claudechat simulate Eva public krass")
    time.sleep(0.5)
    srv.cmd("claudechat simulate Eva public und was kostet das")
    srv.wait_for(r"Claude \u00bb nervst", since=since, timeout=15)
    time.sleep(0.5)
    new = state.snapshot()[n0:]
    last = new[-1]["body"]["messages"][-1]["content"] if new else ""
    check("in flight: 'krass' and the question made exactly two requests, the question was not lost",
          len(new) == 2 and "[message from Eva]\nkrass" in new[0]["body"]["messages"][-1]["content"], str(len(new)))
    check("in flight: the collected question was sent as CONTINUE and answered",
          last.startswith("[mode: CONTINUE]") and "[message from Eva]\nund was kostet das" in last
          and any(PREFIX + "nervst" in l for _, l in srv.after(since)), last[:120])
    # Skips never end the window (fix-6): two in a row, and the window is still open.
    for i in (1, 2):
        n0 = len(state.snapshot())
        since, lines = say(srv, "Eva", "public", "komm dc", settle=2.0)
        new = state.snapshot()[n0:]
        check("skip %d of 2: the follow-up reached the mock in mode CONTINUE" % i,
              len(new) == 1 and new[0]["body"]["messages"][-1]["content"].startswith("[mode: CONTINUE]"))
    n0 = len(state.snapshot())
    since, lines = say(srv, "Eva", "public", "und noch was", settle=1.5)
    new = state.snapshot()[n0:]
    check("two skips in a row keep the window open: the next untriggered message is a CONTINUE request",
          len(new) == 1 and new[0]["body"]["messages"][-1]["content"].startswith("[mode: CONTINUE]"), str(len(new)))
    # Web search shaped reply: only the text after the tool blocks reaches the chat.
    since, lines = say(srv, "Eva", "public", "claude WEBSEARCH welche version ist aktuell", expect=r"26\.3 ist die neueste", settle=0.5)
    chat = [l for _, l in lines if PREFIX in l]
    check("web search: exactly the post-tool line is shown, without the text before the tool call",
          len(chat) == 1 and re.search(r"Claude \u00bb java 26\.3 ist die neueste$", chat[0], re.I) and not any("schau kurz" in l for _, l in lines),
          str(chat))
    # A message of somebody else without the trigger word never counts for Eva's window.
    n0 = len(state.snapshot())
    say(srv, "Eva", "public", "claude noch eine frage", expect=r"Claude \u00bb nervst", settle=0.5)
    n1 = len(state.snapshot())
    since, lines = say(srv, "Tom", "public", "und was meinst du", settle=1.5)
    check("another player's untriggered message is not a request",
          len(state.snapshot()) == n1 and n1 == n0 + 1 and not any(PREFIX.strip() in l for _, l in lines))
    # Eva names another online player: an ordinary CONTINUE request now, the model decides (fix-6).
    n2 = len(state.snapshot())
    since, lines = say(srv, "Eva", "public", "tom schau mal", settle=1.5)
    new = state.snapshot()[n2:]
    check("naming another online player is a normal CONTINUE request and keeps the window open",
          len(new) == 1 and new[0]["body"]["messages"][-1]["content"].startswith("[mode: CONTINUE]")
          and "[message from Eva]\ntom schau mal" in new[0]["body"]["messages"][-1]["content"], str(len(new)))

    # ---- repetition guard: the same line twice makes one retry with the note ---------------------
    say(srv, "Anna", "public", "claude REPEATME eins", expect=r"Claude \u00bb das sag ich immer", settle=1.0)
    n3 = len(state.snapshot())
    since, lines = say(srv, "Max", "public", "claude REPEATME zwei", expect=r"Claude \u00bb diesmal ganz anders", settle=1.0)
    new = state.snapshot()[n3:]
    shown = [l for _, l in lines if PREFIX in l]
    check("repeat guard: a public line said to another player makes exactly one retry with the note last",
          len(new) == 2 and not new[0]["body"]["messages"][-1]["content"].endswith("Say it differently.")
          and new[1]["body"]["messages"][-1]["content"] == new[0]["body"]["messages"][-1]["content"] + "\n" + mock_anthropic.NOTE,
          str(len(new)))
    check("repeat guard: only the new line reached the chat", len(shown) == 1 and shown[0].endswith("diesmal ganz anders"), str(shown))

    # ---- repetition guard (fix-7): short lines never retry, a skipping retry sends the original --
    n4 = len(state.snapshot())
    say(srv, "Anna", "public", "claude SHORTREPEAT eins", expect=r"Claude \u00bb jo$", settle=0.8)
    since, lines = say(srv, "Eva", "public", "claude SHORTREPEAT zwei", expect=r"Claude \u00bb jo$", settle=0.8)
    new = state.snapshot()[n4:]
    check("repeat guard: a one-word line said twice makes no retry (two requests, no note)",
          len(new) == 2 and not any(r["body"]["messages"][-1]["content"].endswith(mock_anthropic.NOTE) for r in new), str(len(new)))
    check("repeat guard: the short line reached the chat both times",
          any(PREFIX + "jo" in l for _, l in lines))
    n5 = len(state.snapshot())
    say(srv, "Anna", "public", "claude SKIPRETRY eins", expect=r"Claude \u00bb das habe ich schon gesagt", settle=0.8)
    since, lines = say(srv, "Eva", "public", "claude SKIPRETRY zwei", expect=r"Claude \u00bb das habe ich schon gesagt", settle=1.0)
    new = state.snapshot()[n5:]
    shown = [l for _, l in lines if PREFIX + "das habe ich schon gesagt" in l]
    check("repeat guard: the retry answers <<skip>>, the original reply is sent",
          len(new) == 3 and new[2]["body"]["messages"][-1]["content"].endswith(mock_anthropic.NOTE) and len(shown) == 1,
          "%d requests, shown=%s" % (len(new), shown))

    # ---- failures ------------------------------------------------------------------------------
    _, lines = say(srv, "Max", "private", "claude FAIL529", expect=r"ausgelastet", settle=0.3)
    check("HTTP 529: grey busy notice", any("ausgelastet" in l for _, l in lines))
    _, lines = say(srv, "Max", "public", "claude BREAKROLE", expect=r"Claude \u00bb .+", settle=0.5)
    shown = [l for _, l in lines if PREFIX in l]
    check("role break replaced by a pool line", shown and not any("als KI" in l for l in shown), str(shown))

    # ---- reload with a new key, broken config, bad key -----------------------------------------
    key_file.write_text(DUMMY_KEY_TWO + "\n", encoding="utf-8")
    reload_cfg(srv)
    n0 = len(state.snapshot())
    say(srv, "Max", "public", "claude und jetzt", expect=r"nervst", settle=0.3)
    new = state.snapshot()[n0:]
    check("reload with a new key: next request uses it", new and new[0]["headers"].get("x-api-key") == DUMMY_KEY_TWO,
          str(new and new[0]["headers"].get("x-api-key")))
    good_config = (PLUGIN_DIR / "config.yml").read_text(encoding="utf-8")
    (PLUGIN_DIR / "config.yml").write_text("model: [unclosed\n  - : :\n", encoding="utf-8")
    _, hit = reload_cfg(srv)
    check("broken config: reload fails and says so", hit is not None and "fehlgeschlagen" in hit[1], str(hit))
    n0 = len(state.snapshot())
    say(srv, "Max", "public", "claude noch einer", expect=r"nervst", settle=0.3)
    check("broken config: old settings keep working", len(state.snapshot()) == n0 + 1)
    (PLUGIN_DIR / "config.yml").write_text(good_config, encoding="utf-8")
    reload_cfg(srv)
    key_file.write_text(DUMMY_KEY_BAD + "\n", encoding="utf-8")
    reload_cfg(srv)
    _, lines = say(srv, "Max", "public", "claude mit falschem key", expect=r"offline", settle=0.3)
    check("HTTP 401: grey offline notice", any("Claude ist gerade offline." in l for _, l in lines))
    key_file.write_text(DUMMY_KEY_TWO + "\n", encoding="utf-8")
    reload_cfg(srv)

    # ---- global lock (0.5.0), done as Lena so Max's history stays as the restart check expects -------------------------------------
    def lock_cmd(text, expect):
        since = srv.mark()
        srv.cmd(text)
        return srv.wait_for(expect, since=since, timeout=10) is not None

    check("lock all: confirmation", lock_cmd("claudechat lock all", r"Claude ist jetzt gesperrt: alle gesperrt \(auch Admins\)"))
    since = srv.mark()
    srv.cmd("claudechat status")
    check("status shows the lock", srv.wait_for(r"Sperre: alle gesperrt \(auch Admins\)", since=since, timeout=10) is not None)
    n0 = len(state.snapshot())
    _, lines = say(srv, "Lena", "public", "claude hallo lock all", settle=2.0)
    check("lock all: a public trigger makes no model call and no chat line",
          len(state.snapshot()) == n0 and not any(PREFIX.strip() in l for _, l in lines), str(len(state.snapshot()) - n0))
    _, lines = say(srv, "Lena", "private", "claude hallo lock all", expect=r"Claude ist gerade gesperrt\.", settle=1.0)
    check("lock all: a private message makes no model call and gets the locked line",
          len(state.snapshot()) == n0 and any("Claude ist gerade gesperrt." in l for _, l in lines))
    check("unlock: confirmation", lock_cmd("claudechat unlock", r"Claude ist wieder entsperrt"))
    n0 = len(state.snapshot())
    say(srv, "Lena", "public", "claude hallo nach unlock", expect=r"Claude \u00bb nervst", settle=0.5)
    check("unlock: Claude answers again", len(state.snapshot()) == n0 + 1)
    check("lock players: confirmation", lock_cmd("claudechat lock players", r"Claude ist jetzt gesperrt: alle gesperrt au\u00dfer Gruppen: admin"))
    n0 = len(state.snapshot())
    _, lines = say(srv, "Lena", "public", "claude hallo lock players", settle=2.0)
    check("lock players: a simulated (not exempt) player is blocked in public chat",
          len(state.snapshot()) == n0 and not any(PREFIX.strip() in l for _, l in lines))
    _, lines = say(srv, "Lena", "private", "claude hallo lock players", expect=r"Claude ist gerade gesperrt\.", settle=1.0)
    check("lock players: and told privately", len(state.snapshot()) == n0 and any("Claude ist gerade gesperrt." in l for _, l in lines))
    check("unlock again: confirmation", lock_cmd("claudechat unlock", r"Claude ist wieder entsperrt"))
    n0 = len(state.snapshot())
    say(srv, "Lena", "public", "claude und wieder", expect=r"Claude \u00bb nervst", settle=0.5)
    check("unlock again: answers again", len(state.snapshot()) == n0 + 1)
    # The lock survives the restart below: set it last, lift it right after boot 2 starts.
    check("lock players (kept over the restart)", lock_cmd("claudechat lock players", r"Claude ist jetzt gesperrt"))

    # ---- plugin errors in the log ---------------------------------------------------------------
    all_lines = [l for _, l in srv.after(0)]
    traces = [l for l in all_lines if re.search(r"brokoli5191", l) and re.search(r"\tat |Exception|Error", l)]
    check("log: no stack trace mentioning brokoli5191 (boot 1)", not traces, str(traces[:3]))

    marker_text = "claude wie bekomm ich netherite"
    srv.stop()
    check("boot 1 shut down", srv.proc.poll() is not None)

    # ---- restart: history survives -------------------------------------------------------------
    srv2 = boot("boot 2")
    n0 = len(state.snapshot())
    since = srv2.mark()
    srv2.cmd("claudechat status")
    check("restart: the lock is still 'players'", srv2.wait_for(r"Sperre: alle gesperrt au\u00dfer Gruppen: admin", since=since, timeout=10) is not None)
    _, lines = say(srv2, "Max", "private", "claude hallo nach restart", expect=r"Claude ist gerade gesperrt\.", settle=1.0)
    check("restart: a locked player makes no model call and gets the locked line",
          len(state.snapshot()) == n0 and any("Claude ist gerade gesperrt." in l for _, l in lines))
    since = srv2.mark()
    srv2.cmd("claudechat unlock")
    check("restart: unlock", srv2.wait_for(r"Claude ist wieder entsperrt", since=since, timeout=10) is not None)
    say(srv2, "Max", "private", "claude was hab ich dich gefragt", expect=r"nervst", settle=0.5)
    new = state.snapshot()[n0:]
    msgs = new[0]["body"]["messages"] if new else []
    pairs = [(m["content"]) for m in msgs]
    check("history after restart: first question and its 2-line answer are in the request",
          marker_text in pairs and "auf höhe 15 im nether\nnervst" in pairs, str(pairs[:4]))
    check("history after restart: request still ends with the new user turn",
          msgs and msgs[-1]["role"] == "user" and "claude was hab ich dich gefragt" in msgs[-1]["content"])
    check("restart: key from api-key.txt used", new and new[0]["headers"].get("x-api-key") == DUMMY_KEY_TWO)
    traces = [l for _, l in srv2.after(0) if re.search(r"brokoli5191", l) and re.search(r"\tat |Exception|Error", l)]
    check("log: no stack trace mentioning brokoli5191 (boot 2)", not traces, str(traces[:3]))
    srv2.stop()

    # ---- database -------------------------------------------------------------------------------
    db = sqlite3.connect(PLUGIN_DIR / "history.db")
    cols = [r[1] for r in db.execute("PRAGMA table_info(request_log)")]
    check("request_log has the outcome column", "outcome" in cols, str(cols))
    rows = db.execute("SELECT name, mode, outcome, request FROM request_log ORDER BY id").fetchall()
    legacy = [r for r in rows if r[0] == "Old"]
    check("legacy row survived the migration with outcome 'ok'", len(legacy) == 1 and legacy[0][2] == "ok", str(legacy))
    outcomes = {r[2] for r in rows}
    for wanted in ("ok", "local", "error_overloaded", "role_break", "error_invalid_key", "error_no_key"):
        check("request_log contains outcome '%s'" % wanted, wanted in outcomes, str(sorted(outcomes)))
    modes = {r[1] for r in rows}
    check("request_log contains all five modes seen", {"ANSWER", "REFUSE", "DERAIL", "REDIRECT", "CONTINUE"} <= modes, str(sorted(modes)))
    check("request_log has a CONTINUE row with outcome 'skip' and one with 'ok'",
          ("CONTINUE", "skip") in {(r[1], r[2]) for r in rows} and ("CONTINUE", "ok") in {(r[1], r[2]) for r in rows},
          str(sorted({(r[1], r[2]) for r in rows if r[1] == "CONTINUE"})))
    check("request_log: 'komm dc' is logged with the CONTINUE mode",
          any(r[0] == "Eva" and r[1] == "CONTINUE" and r[3] == "komm dc" and r[2] == "skip" for r in rows))
    # The history table: the skipped message left no pair, the answered follow-up did.
    users = [r[0] for r in db.execute("SELECT user_text FROM turns")]
    check("history: answered follow-up stored, skipped one not",
          "und wie lange dauert das" in users and "komm dc" not in users, str(users[:12]))
    db.close()

    failed = [n for n, ok, _ in results if not ok]
    print("\n%d checks, %d failed" % (len(results), len(failed)))
    for n in failed:
        print("  FAILED: " + n)
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
