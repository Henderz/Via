#!/usr/bin/env python3
"""A made-up llama.cpp server for the emulator tests. It answers depending on the last message."""
import json
import select
import ssl
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

folder = sys.argv[1]
ALLOWED = {"model", "messages", "stream", "chat_template_kwargs", "reasoning_effort", "max_tokens", "temperature", "top_p"}


def event(text):
    with open(f"{folder}/events.log", "a") as f:
        f.write(text + "\n")


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *args):
        pass

    def send(self, code, data, headers=()):
        body = data if isinstance(data, bytes) else json.dumps(data, ensure_ascii=False).encode()
        self.send_response(code)
        for name, value in headers:
            self.send_header(name, value)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def error(self, code, kind, message):
        self.send(code, {"error": {"code": code, "message": message, "type": kind}})

    def reply(self, text, **message):
        self.send(200, {"choices": [{"finish_reason": "stop", "message": {"role": "assistant", "content": text, **message}}]})

    def do_GET(self):
        if self.path == "/health":
            self.send(200, {"status": "ok"})
        else:
            event(f"unexpected GET {self.path}")
            self.send(404, {})

    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        extra = body["messages"][-1]["content"] == "extra"
        if extra and body["model"] == "your-model-name":
            return self.reply(json.dumps({k: body[k] for k in ("reasoning_effort", "top_k")}, separators=(",", ":")))
        if (self.path != "/v1/chat/completions" or not set(body) <= ALLOWED or body["model"] != "your-model-name"
                or body["chat_template_kwargs"] != {"enable_thinking": False} or body["reasoning_effort"] != "none" or "Authorization" in self.headers):
            event("unexpected POST")
            return self.send(500, {})
        text = body["messages"][-1]["content"]
        if "different key" in text:
            event("different key")
        if text.startswith("hang"):
            return self.hang(text)
        if text == "slow":
            time.sleep(2)
            self.reply("slow")
        elif text == "big":
            self.reply("z" * 3_000_000)
        elif text == "too big":
            self.reply("z" * 4_300_000)
        elif len(text) > 1000:
            self.reply(f"length: {len(text)}")
        elif text == "context":
            self.error(400, "exceed_context_size_error", "request (9000 tokens) exceeds the available context size (8192 tokens), try increasing it")
        elif text == "loading":
            self.error(503, "unavailable_error", "Loading model")
        elif text == "redirect":
            self.send(307, {}, [("Location", "/elsewhere")])
        elif text == "only thinking":
            self.reply("", reasoning_content="secret")
        elif text == "thinking":
            self.reply("<think>secret</think>\n\nanswer")
        else:
            self.reply("echo: " + text)

    def hang(self, text):
        """Never answers, and notes when the client closes the connection, like llama.cpp does."""
        event(f"started {text}")
        for _ in range(600):
            if select.select([self.connection], [], [], 0.1)[0]:
                event(f"closed {text}")
                self.close_connection = True
                return


def serve(port, name):
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain(f"{folder}/{name}.pem", f"{folder}/{name}.key")
    server = ThreadingHTTPServer(("127.0.0.1", port), Handler)
    server.daemon_threads = True
    server.socket = context.wrap_socket(server.socket, server_side=True, do_handshake_on_connect=False)
    threading.Thread(target=server.serve_forever).start()


serve(8443, "right")
serve(8444, "wrong")
serve(8445, "named")
event("ready")
