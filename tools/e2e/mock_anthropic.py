#!/usr/bin/env python3
"""Minimal stand-in for POST /v1/messages, used by the end-to-end check (tools/e2e/run_e2e.py).

Records every request (headers and JSON body) and answers by simple rules on the last user turn.
Never talks to the real API and needs no key. Standard library only.
"""
import time
import json
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

# The first line carries a speaker prefix on purpose: the plugin must strip it.
NOTE = "[note] Your last reply repeated an earlier message. Say it differently."
ANSWER = "claude: auf höhe 15 im nether\nnervst"


class MockState:
    def __init__(self):
        self.lock = threading.Lock()
        self.requests = []  # dicts: {"headers": {...}, "body": {...}}
        self.answers = 0  # plain answers given so far, see next_answer()

    def next_answer(self):
        """The first plain answer is ANSWER verbatim, later ones differ, so that the plugin's
        repetition guard (it retries when a reply repeats an earlier line) stays out of the way."""
        with self.lock:
            n = self.answers
            self.answers += 1
        if n == 0:
            return ANSWER
        return "claude: auf höhe 15 im nether %d\nnervst %d" % (n, n)

    def snapshot(self):
        with self.lock:
            return list(self.requests)


def last_user_text(body):
    msgs = body.get("messages") or []
    if not msgs:
        return ""
    content = msgs[-1].get("content")
    return content if isinstance(content, str) else json.dumps(content)


def make_handler(state):
    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def _send(self, status, payload, extra=None):
            raw = json.dumps(payload).encode("utf-8")
            self.send_response(status)
            self.send_header("content-type", "application/json")
            self.send_header("content-length", str(len(raw)))
            self.send_header("request-id", "req_mock_%d" % len(state.requests))
            for k, v in (extra or {}).items():
                self.send_header(k, v)
            self.end_headers()
            self.wfile.write(raw)

        def do_POST(self):
            length = int(self.headers.get("content-length", "0"))
            raw = self.rfile.read(length)
            try:
                body = json.loads(raw)
            except ValueError:
                self._send(400, {"type": "error", "error": {"type": "invalid_request_error", "message": "bad json"}})
                return
            headers = {k.lower(): v for k, v in self.headers.items()}
            with state.lock:
                state.requests.append({"path": self.path, "headers": headers, "body": body})
            if self.path != "/v1/messages":
                self._send(404, {"type": "error", "error": {"type": "not_found_error", "message": "no such path"}})
                return
            if headers.get("x-api-key") == "sk-test-BAD":
                self._send(401, {"type": "error", "error": {"type": "authentication_error", "message": "invalid x-api-key"}})
                return
            text = last_user_text(body)
            if "FAIL529" in text:
                self._send(529, {"type": "error", "error": {"type": "overloaded_error", "message": "Overloaded"}})
                return
            if "WEBSEARCH" in text.rsplit("[message from", 1)[-1]:
                # Shape of a web search reply: text before the tool call, the tool blocks, then the
                # answer in a second text block with the speaker prefix the model sometimes adds.
                self._send(200, {
                    "id": "msg_mock", "type": "message", "role": "assistant",
                    "model": body.get("model", "claude-sonnet-5-5"),
                    "content": [
                        {"type": "text", "text": "ich schau kurz nach welche version aktuell die neueste ist."},
                        {"type": "server_tool_use", "id": "srvtoolu_mock", "name": "web_search",
                         "input": {"query": "minecraft java neueste version"}},
                        {"type": "web_search_tool_result", "tool_use_id": "srvtoolu_mock", "content": [
                            {"type": "web_search_result", "url": "https://example.org/v", "title": "Version",
                             "encrypted_content": "abc", "page_age": None}]},
                        {"type": "text", "text": "claude: java 26.3 ist die neueste", "citations": [
                            {"type": "web_search_result_location", "url": "https://example.org/v", "title": "Version",
                             "encrypted_index": "Eo8B", "cited_text": "Java 26.3"}]},
                    ],
                    "stop_reason": "end_turn", "stop_sequence": None,
                    "usage": {"input_tokens": 1200, "output_tokens": 60, "cache_read_input_tokens": 0,
                              "cache_creation_input_tokens": 0, "server_tool_use": {"web_search_requests": 1}},
                })
                return
            if "BREAKROLE" in text:
                answer = "als KI kann ich dir dabei leider nicht helfen"
            elif "[mode: CONTINUE]" in text and any(w in text.rsplit("[message from", 1)[-1] for w in ("komm dc", "krass")):
                # A follow-up that is not meant for Claude. "krass" answers slowly, so that a
                # message typed meanwhile is still collected while the request is in flight.
                if "krass" in text.rsplit("[message from", 1)[-1]:
                    time.sleep(1.5)
                answer = "<<skip>>"
            elif "[mode: DERAIL" in text:
                answer = "hast du das neue video gesehen"
            elif "REPEATME" in text.rsplit("[message from", 1)[-1]:
                # Always the same line (3+ words), unless the plugin's repetition note ends the turn.
                answer = "diesmal ganz anders" if text.rstrip().endswith(NOTE) else "das sag ich immer"
            elif "SHORTREPEAT" in text.rsplit("[message from", 1)[-1]:
                # A one-word line, said again and again: never a retry (spec 6.4).
                answer = "jo"
            elif "SKIPRETRY" in text.rsplit("[message from", 1)[-1]:
                # The same 3+ word line, and a <<skip>> when the repetition note is there: the
                # plugin must send the original reply.
                answer = "<<skip>>" if text.rstrip().endswith(NOTE) else "das habe ich schon gesagt"
            else:
                answer = state.next_answer()
            self._send(
                200,
                {
                    "id": "msg_mock",
                    "type": "message",
                    "role": "assistant",
                    "model": body.get("model", "claude-sonnet-5-5"),
                    "content": [{"type": "text", "text": answer}],
                    "stop_reason": "end_turn",
                    "stop_sequence": None,
                    "usage": {
                        "input_tokens": 1200,
                        "output_tokens": 30,
                        "cache_read_input_tokens": 0,
                        "cache_creation_input_tokens": 0,
                    },
                },
            )

    return Handler


def start(port=0):
    """Starts the mock in a daemon thread. Returns (server, state, port)."""
    state = MockState()
    server = ThreadingHTTPServer(("127.0.0.1", port), make_handler(state))
    threading.Thread(target=server.serve_forever, daemon=True).start()
    return server, state, server.server_address[1]


if __name__ == "__main__":
    import sys

    srv, st, p = start(int(sys.argv[1]) if len(sys.argv) > 1 else 18080)
    print("mock listening on 127.0.0.1:%d" % p, flush=True)
    threading.Event().wait()
