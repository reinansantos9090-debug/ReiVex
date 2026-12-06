#!/usr/bin/env python3
"""Manual experiment over loopback; no Android device or external host required."""
import concurrent.futures, hashlib, http.client, http.server, re, statistics, threading, time
SIZE=32*1024*1024
DATA=bytes(range(256))*(SIZE//256)
HASH=hashlib.sha256(DATA).hexdigest()

class Handler(http.server.BaseHTTPRequestHandler):
    latency=0
    def log_message(self,*args): pass
    def do_GET(self):
        m=re.fullmatch(r'bytes=(\d+)-(\d+)',self.headers.get('Range',''))
        if not m: self.send_error(400); return
        start,end=map(int,m.groups())
        if not 0<=start<=end<SIZE: self.send_error(416); return
        time.sleep(self.latency)
        self.send_response(206)
        self.send_header('Content-Length',str(end-start+1))
        self.send_header('Content-Range',f'bytes {start}-{end}/{SIZE}')
        self.send_header('ETag','"fixed"')
        self.end_headers()
        self.wfile.write(memoryview(DATA)[start:end+1])

server=http.server.ThreadingHTTPServer(('127.0.0.1',0),Handler)
thread=threading.Thread(target=server.serve_forever,daemon=True);thread.start()
def request(start,end):
    conn=http.client.HTTPConnection('127.0.0.1',server.server_address[1],timeout=5)
    try:
        conn.request('GET','/synthetic.bin',headers={'Range':f'bytes={start}-{end}'})
        response=conn.getresponse()
        assert response.status==206 and response.getheader('ETag')=='"fixed"'
        assert response.getheader('Content-Range')==f'bytes {start}-{end}/{SIZE}'
        data=response.read(); assert len(data)==end-start+1
        return data
    finally:
        conn.close()

def wave(part_bytes,connections=4):
    before=time.perf_counter()
    digest=hashlib.sha256()
    requests=0
    with concurrent.futures.ThreadPoolExecutor(connections) as pool:
        for base in range(0,SIZE,part_bytes*connections):
            futures=[pool.submit(request,offset,min(offset+part_bytes-1,SIZE-1))
                     for offset in range(base,min(base+part_bytes*connections,SIZE),part_bytes)]
            requests+=len(futures)
            for f in futures: digest.update(f.result())
    assert digest.hexdigest()==HASH
    return time.perf_counter()-before, requests

try:
    for ms in (0,80):
        Handler.latency=ms/1000
        for part in (1,2,4):
            outcomes=[wave(part*1024*1024) for _ in range(3)]
            print(f'RTT técnico {ms:2d} ms; parte {part} MiB; {outcomes[0][1]} requisições; mediana {statistics.median(x[0] for x in outcomes):.3f}s; orçamento de payload por onda {part*4} MiB; SHA-256 íntegro',flush=True)
finally:
    server.shutdown()
