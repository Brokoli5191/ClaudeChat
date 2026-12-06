#!/usr/bin/env python3
"""Minimal stand-in for POST /v1/messages, used by the end-to-end check (tools/e2e/run_e2e.py).

Records every request (headers and JSON body) and answers by simple rules on the last user turn.
Never talks to the real API and needs no key. Standard library only.
"""
import json
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

# The first line carries a speaker prefix on purpose: the plugin must strip it.
ANSWER = "claude: auf höhe 15 im nether\nnervst"


class MockState:
    def __init__(self):
        self.lock = threading.Lock()
        self.requests = []  # dicts: {"headers": {...}, "body": {...}}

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
            if "BREAKROLE" in text:
                answer = "als KI kann ich dir dabei leider nicht helfen"
            elif "[mode: CONTINUE]" in text and "komm dc" in text.rsplit("[message from", 1)[-1]:
                # A follow-up that is not meant for Claude.
                answer = "<<skip>>"
            elif "[mode: DERAIL" in text:
                answer = "hast du das neue video gesehen"
            else:
                answer = ANSWER
            self._send(
                200,
                {
                    "id": "msg_mock",
                    "type": "message",
                    "role": "assistant",
                    "model": body.get("model", "claude-haiku-5-5"),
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
