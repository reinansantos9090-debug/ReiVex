"""Offline loopback tests for authenticated desktop transport; no Android emulator."""
import contextlib
import hashlib
import http.server
import json
from pathlib import Path
import shutil
import ssl
import subprocess
import tempfile
import threading
import unittest

import reivex_nearby as client


@unittest.skipUnless(shutil.which("openssl"), "OpenSSL is needed for local TLS fixtures")
class NearbyTlsTests(unittest.TestCase):
    def setUp(self):
        w = tempfile.TemporaryDirectory()
        self.addCleanup(w.cleanup)
        self.directory = Path(w.name)

    def new_cert(self, label, ip="127.0.0.1"):
        pem, key = (self.directory / (label + suffix) for suffix in (".pem", ".key"))
        subprocess.run(["openssl", "req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:prime256v1",
                        "-nodes", "-subj", "/CN=ReiVex test only", "-addext", "subjectAltName=IP:" + ip,
                        "-addext", "basicConstraints=critical,CA:FALSE", "-days", "1",
                        "-keyout", str(key), "-out", str(pem)],
                       check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        digest = hashlib.sha256(ssl.PEM_cert_to_DER_cert(pem.read_text())).hexdigest()
        return pem, key, digest

    @contextlib.contextmanager
    def serve(self, cert, key):
        requests = []

        class Handler(http.server.BaseHTTPRequestHandler):
            def handle(self):
                try:
                    super().handle()
                except (BrokenPipeError, ConnectionResetError):
                    # A certificate-only probe closes before any HTTP request.
                    pass

            def log_message(self, *args):
                pass

            def do_POST(self):
                requests.append((self.path, self.headers.get("Origin"), self.rfile.read(int(self.headers["Content-Length"]))))
                if self.path == "/api/pair":
                    self.reply({"token": "A" * 43})
                elif self.path.endswith("/ticket"):
                    self.reply({"url": "/transfer/" + "T" * 43})
                else:
                    self.reply({"ok": True})

            def do_GET(self):
                if self.path.startswith("/transfer/"):
                    self.reply(b"real fixture bytes")
                elif self.path == "/redirect":
                    self.send_response(302)
                    self.send_header("Location", "https://example.test/")
                    self.send_header("Content-Length", "0")
                    self.end_headers()
                else:
                    self.reply({"items": [{"id": "a" * 32, "kind": "file", "name": "arquivo.bin"}]})

            def reply(self, payload):
                data = payload if isinstance(payload, bytes) else json.dumps(payload).encode("utf-8")
                self.send_response(200)
                self.send_header("Content-Length", str(len(data)))
                self.end_headers()
                self.wfile.write(data)

        server = http.server.HTTPServer(("127.0.0.1", 0), Handler)
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        ctx.minimum_version = ssl.TLSVersion.TLSv1_2
        ctx.load_cert_chain(cert, key)
        server.socket = ctx.wrap_socket(server.socket, server_side=True)
        worker = threading.Thread(target=server.serve_forever, daemon=True)
        worker.start()
        try:
            yield server.server_port, requests
        finally:
            server.shutdown()
            server.server_close()
            worker.join()

    def test_accepts_only_verified_certificate_for_the_correct_ip(self):
        cert, key, pin = self.new_cert("host")
        with self.serve(cert, key) as (port, requests):
            peer = client.Peer("127.0.0.1", port, client.trusted_context(cert, pin))
            peer.pair("652004", "computador")
            self.assertEqual(len(peer.token), 43)
            self.assertEqual(requests[0][0], "/api/pair")
            self.assertEqual(requests[0][1], "https://127.0.0.1:" + str(port))

    def test_refuses_a_different_server_before_http_credentials_are_sent(self):
        cert, _, pin = self.new_cert("expected")
        other, key, _ = self.new_cert("untrusted")
        with self.serve(other, key) as (port, requests):
            peer = client.Peer("127.0.0.1", port, client.trusted_context(cert, pin))
            with self.assertRaises(ssl.SSLCertVerificationError):
                peer.pair("652004", "computador")
            self.assertEqual(requests, [])

    def test_refuses_wrong_ip_san_even_when_the_certificate_is_known(self):
        cert, key, pin = self.new_cert("wrong_ip", "127.0.0.2")
        with self.serve(cert, key) as (port, requests):
            peer = client.Peer("127.0.0.1", port, client.trusted_context(cert, pin))
            with self.assertRaises(ssl.SSLCertVerificationError):
                peer.pair("652004", "computador")
            self.assertEqual(requests, [])

    def test_uses_tls_for_files_and_text_and_does_not_follow_redirects(self):
        cert, key, pin = self.new_cert("transfer")
        with self.serve(cert, key) as (port, requests):
            peer = client.Peer("127.0.0.1", port, client.trusted_context(cert, pin))
            peer.pair("652004", "computador")
            offer = peer.offers()[0]
            target = self.directory / "received.bin"
            peer.fetch(offer["id"], target)
            self.assertEqual(target.read_bytes(), b"real fixture bytes")
            with self.assertRaises(FileExistsError):
                peer.fetch(offer["id"], target)
            self.assertEqual(target.read_bytes(), b"real fixture bytes")
            peer.send_file(target)
            peer.send_text("texto de teste")
            self.assertIn(("/api/upload", "https://127.0.0.1:" + str(port), b"real fixture bytes"), requests)
            self.assertIn(("/api/text", "https://127.0.0.1:" + str(port), b"texto de teste"), requests)
            with self.assertRaises(client.TransferError):
                peer.json("GET", "/redirect")
            peer.close()

    def test_fetching_public_certificate_never_sends_a_pairing_request(self):
        cert, key, pin = self.new_cert("public")
        with self.serve(cert, key) as (port, requests):
            with self.assertRaises(client.TransferError):
                client.obtain_public_anchor("127.0.0.1", port, "0" * 64)
            self.assertEqual(requests, [])
            trust = client.obtain_public_anchor("127.0.0.1", port, pin)
            self.assertEqual(requests, [])
            peer = client.Peer("127.0.0.1", port, trust)
            peer.pair("652004", "computador")
            self.assertEqual(len(requests), 1)

    def test_refuses_certificate_file_with_a_different_fingerprint(self):
        cert, _, pin = self.new_cert("host")
        with self.assertRaises(client.TransferError):
            client.trusted_context(cert, "0" * len(pin))


if __name__ == "__main__":
    unittest.main()
