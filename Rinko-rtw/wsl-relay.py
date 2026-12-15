"""Relay Minecraft status and character chat to the PrismLauncher JVM on Windows."""

import argparse
from http.server import BaseHTTPRequestHandler, HTTPServer
from subprocess import run, TimeoutExpired


class StatusRelay(BaseHTTPRequestHandler):
    def handle(self):
        try:
            super().handle()
        except (BrokenPipeError, ConnectionResetError, TimeoutError):
            pass

    def do_GET(self):
        if self.path != "/v1/status":
            self.send_error(404)
            return
        self.forward([])

    def do_POST(self):
        if self.path not in ("/v1/chat", "/v1/inbox", "/v1/tools"):
            self.send_error(404)
            return
        if ("Origin" in self.headers or self.headers.get("X-Rinko-Bridge") != "1"
                or self.headers.get("Content-Type") != "application/json"):
            self.send_error(403)
            return
        try:
            length = int(self.headers.get("Content-Length", "0"))
        except ValueError:
            length = 0
        if not 1 <= length <= 48 * 1024:
            self.send_error(400)
            return
        self.connection.settimeout(2)
        self.forward(
            ["-H", "Content-Type: application/json", "-H", "X-Rinko-Bridge: 1",
             "--data-binary", "@-"],
            self.rfile.read(length),
        )

    def forward(self, options, body=None):
        try:
            response = run(
                [
                    "/mnt/c/Windows/System32/curl.exe", "-q", "--noproxy", "*", "-sS",
                    "--max-time", "2", "--max-filesize", "65536",
                    "--write-out", "\n%{http_code}", *options,
                    f"http://127.0.0.1:{self.server.minecraft_port}{self.path}",
                ],
                input=body, capture_output=True, timeout=2.25,
            )
        except (OSError, TimeoutExpired):
            self.send_error(503, "Minecraft status unavailable")
            return
        if response.returncode != 0:
            self.send_error(503, "Minecraft status unavailable")
            return

        payload, _, code = response.stdout.rpartition(b"\n")
        if not code.isdigit() or not 200 <= int(code) <= 599:
            self.send_error(502)
            return
        self.send_response(int(code))
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, default=8767, help="Listen port in WSL")
    parser.add_argument("--minecraft-port", type=int, default=8765, help="Mod port in Windows")
    args = parser.parse_args()
    if not all(1 <= port <= 65535 for port in (args.port, args.minecraft_port)):
        parser.error("ports must be between 1 and 65535")
    if args.port == args.minecraft_port:
        parser.error("WSL and Windows ports must differ to avoid a loop through WSL localhost forwarding")
    with HTTPServer(("127.0.0.1", args.port), StatusRelay) as server:
        server.minecraft_port = args.minecraft_port
        print(f"WSL :{args.port} → Windows :{args.minecraft_port} (status, chat, tools)", flush=True)
        server.serve_forever()
