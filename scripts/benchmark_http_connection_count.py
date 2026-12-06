#!/usr/bin/env python3
"""Compare 16/32 HTTP Range requests on loopback at the same 16 MiB payload budget."""
import concurrent.futures
import hashlib
import http.client
import http.server
import re
import statistics
import threading
import time

MIB = 1024 * 1024
BUDGET = 16 * MIB
DATA = bytes(range(256)) * (64 * MIB // 256)
CHECKSUM = hashlib.sha256(DATA).hexdigest()

class Origin(http.server.ThreadingHTTPServer):
    request_queue_size = 96
    daemon_threads = True

class Handler(http.server.BaseHTTPRequestHandler):
    delay = 0
    cap = 0
    def log_message(self, *args):
        pass
    def do_GET(self):
        match = re.fullmatch(r"bytes=(\d+)-(\d+)", self.headers.get("Range", ""))
        if not match:
            self.send_error(400)
            return
        start, end = map(int, match.groups())
        if not 0 <= start <= end < len(DATA):
            self.send_error(416)
            return
        # Model a server-side per-connection rate ceiling by delaying
        # proportionally to this response's length, independent of its peers.
        simulated_transfer = (end - start + 1) / self.cap if self.cap else 0
        time.sleep(self.delay + simulated_transfer)
        self.send_response(206)
        self.send_header("Content-Range", f"bytes {start}-{end}/{len(DATA)}")
        self.send_header("Content-Length", str(end - start + 1))
        self.send_header("ETag", '"fixture"')
        self.end_headers()
        self.wfile.write(memoryview(DATA)[start:end+1])

def fetch(port, start, end):
    conn = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
    try:
        conn.request("GET", "/fixture.bin", headers={"Range": f"bytes={start}-{end}"})
        res = conn.getresponse()
        assert res.status == 206
        assert res.getheader("Content-Range") == f"bytes {start}-{end}/{len(DATA)}"
        assert res.getheader("ETag") == '"fixture"'
        data = res.read()
        assert len(data) == end - start + 1
        return data
    finally:
        conn.close()

def sample(port, connections):
    before = time.perf_counter()
    digest = hashlib.sha256()
    part = BUDGET // connections
    with concurrent.futures.ThreadPoolExecutor(connections) as pool:
        for base in range(0, len(DATA), BUDGET):
            stop = min(base + BUDGET, len(DATA))
            futures = [pool.submit(fetch, port, offset, min(stop - 1, offset + part - 1))
                       for offset in range(base, stop, part)]
            for future in futures:
                digest.update(future.result())
    assert digest.hexdigest() == CHECKSUM
    return time.perf_counter() - before

def main():
    with Origin(("127.0.0.1", 0), Handler) as origin:
        runner = threading.Thread(target=origin.serve_forever, daemon=True)
        runner.start()
        try:
            for ms, cap in ((0, 0), (80, 0), (80, 2)):
                Handler.delay = ms / 1000
                Handler.cap = cap * MIB
                readings = {16: [], 32: []}
                for trial in range(5):
                    for count in ((16, 32) if trial % 2 == 0 else (32, 16)):
                        readings[count].append(sample(origin.server_port, count))
                for count, values in readings.items():
                    print(f"delay={ms}ms modeled_cap={cap or 'none'}MiB/s-per-connection parts={count} part={BUDGET//count//1024}KiB "
                          f"requests={len(DATA)//(BUDGET//count)} median={statistics.median(values):.3f}s "
                          f"payload_budget=16MiB sha256=ok")
        finally:
            origin.shutdown()
            runner.join()

if __name__ == "__main__":
    main()
