#!/usr/bin/env python3
"""
Extract public chat messages from Paper/Purpur server logs.

Reads latest.log and rotated *.log.gz files, keeps only lines written by the
"Async Chat Thread" (where Paper logs player chat), strips colour codes and
"[Not Secure]" markers, and writes one message per line:

    2026-11-30 14:02:33 <Max> claude wie bekomm ich netherite

Whispers (/msg, /tell, /w), commands, joins, deaths and other server output are
not included.

Usage:
    python filter_chat.py <logs-folder-or-files...> [-o chat.txt] [--jsonl chat.jsonl]
"""
import argparse
import datetime as dt
import gzip
import json
import re
import sys
from collections import Counter
from pathlib import Path

LINE = re.compile(r"^\[(?P<time>\d{2}:\d{2}:\d{2})(?: [A-Z]+)?\] \[(?P<thread>[^\]]+?)/(?P<level>[A-Z]+)\]: (?P<msg>.*)$")
COLOR = re.compile(r"\x1b\[[0-9;]*m|§[0-9a-fk-orx]", re.IGNORECASE)
NOT_SECURE = re.compile(r"^\[Not Secure\]\s*")
VANILLA = re.compile(r"^<(?P<name>[A-Za-z0-9_]{2,16})> (?P<msg>.*)$")
# Formatted chat (LPC etc.): optional prefix, MC name, separator, message.
FORMATTED = re.compile(r"^(?P<prefix>.*?)(?P<name>[A-Za-z0-9_]{2,16})\s*(?::|»|>>|\||->)\s+(?P<msg>.*)$")
FILE_DATE = re.compile(r"(\d{4}-\d{2}-\d{2})")


def log_files(paths):
    for p in map(Path, paths):
        if p.is_dir():
            yield from sorted(p.glob("*.log.gz"))
            yield from sorted(p.glob("*.log"))
        elif p.exists():
            yield p
        else:
            print(f"skip, not found: {p}", file=sys.stderr)


def file_date(path):
    m = FILE_DATE.search(path.name)
    if m:
        return m.group(1)
    return dt.date.fromtimestamp(path.stat().st_mtime).isoformat()


def read_lines(path):
    opener = gzip.open if path.suffix == ".gz" else open
    with opener(path, "rt", encoding="utf-8", errors="replace") as f:
        for line in f:
            yield line.rstrip("\r\n")


def parse_chat(text):
    text = NOT_SECURE.sub("", COLOR.sub("", text)).strip()
    m = VANILLA.match(text) or FORMATTED.match(text)
    if m:
        return m.group("name"), m.group("msg").strip()
    return None, text


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("inputs", nargs="+", help="logs folder or individual .log/.log.gz files")
    ap.add_argument("-o", "--output", default="chat.txt")
    ap.add_argument("--jsonl", help="optional JSON Lines output")
    args = ap.parse_args()

    rows = []
    for path in log_files(args.inputs):
        date = file_date(path)
        for line in read_lines(path):
            m = LINE.match(line)
            if not m or "Async Chat Thread" not in m.group("thread"):
                continue
            name, msg = parse_chat(m.group("msg"))
            if msg:
                rows.append({"date": date, "time": m.group("time"), "name": name, "message": msg})

    rows.sort(key=lambda r: (r["date"], r["time"]))
    with open(args.output, "w", encoding="utf-8") as out:
        for r in rows:
            who = f"<{r['name']}>" if r["name"] else "<?>"
            out.write(f"{r['date']} {r['time']} {who} {r['message']}\n")
    if args.jsonl:
        with open(args.jsonl, "w", encoding="utf-8") as out:
            for r in rows:
                out.write(json.dumps(r, ensure_ascii=False) + "\n")

    unparsed = sum(1 for r in rows if not r["name"])
    print(f"{len(rows)} chat messages -> {args.output}", file=sys.stderr)
    if unparsed:
        print(f"{unparsed} without recognised player name (marked <?>)", file=sys.stderr)
    for name, n in Counter(r["name"] for r in rows if r["name"]).most_common():
        print(f"  {name}: {n}", file=sys.stderr)


if __name__ == "__main__":
    main()
