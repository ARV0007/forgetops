#!/usr/bin/env python3
"""A tiny read-only Git server for the test on your own computer: Argo CD fetches from here instead of GitHub.

    python3 git_server.py PATH/TO/REPO.git PORT
"""
import gzip
import subprocess
import sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

REPO, PORT = sys.argv[1], int(sys.argv[2])


class Git(BaseHTTPRequestHandler):
    def git(self, *args, data=b""):
        return subprocess.run(["git", "upload-pack", "--stateless-rpc", *args, REPO], input=data, capture_output=True,
                              env={"PATH": "/usr/bin:/bin:/usr/local/bin:/opt/homebrew/bin",
                                   "GIT_PROTOCOL": self.headers.get("Git-Protocol", "")}).stdout

    def answer(self, kind, body):
        self.send_response(200)
        self.send_header("Content-Type", f"application/x-git-upload-pack-{kind}")
        self.send_header("Cache-Control", "no-cache")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        if self.path.endswith("/info/refs?service=git-upload-pack"):
            self.answer("advertisement", b"001e# service=git-upload-pack\n0000" + self.git("--advertise-refs"))
        else:
            self.send_error(404)

    def do_POST(self):
        if not self.path.endswith("/git-upload-pack"):
            return self.send_error(403)            # reading only; pushing is not possible here
        if self.headers.get("Transfer-Encoding", "").lower() == "chunked":
            data = b""
            while size := int(self.rfile.readline().split(b";")[0], 16):
                data += self.rfile.read(size)
                self.rfile.readline()
            self.rfile.readline()
        else:
            data = self.rfile.read(int(self.headers.get("Content-Length", 0)))
        if self.headers.get("Content-Encoding") == "gzip":
            data = gzip.decompress(data)
        self.answer("result", self.git(data=data))

    def log_message(self, *args):
        pass


ThreadingHTTPServer(("127.0.0.1", PORT), Git).serve_forever()
