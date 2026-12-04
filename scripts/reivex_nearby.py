#!/usr/bin/env python3
"""Optional computer client for a ReiVex Wi-Fi session (Python 3.10+, standard library)."""
import argparse
import getpass
import hashlib
import hmac
import http.client
import ipaddress
import json
import os
from pathlib import Path
import re
import ssl
import stat
import time
from urllib.parse import quote

MAX_FILE = 256 * 1024 * 1024
MAX_TEXT = 16 * 1024
MAX_JSON = 6 * 1024 * 1024
BUFFER = 128 * 1024
PAIR = re.compile(r"[A-Za-z0-9_-]{6,128}\Z")
ITEM = re.compile(r"[a-f0-9]{32}\Z")
TICKET = re.compile(r"/transfer/[A-Za-z0-9_-]{32,64}\Z")
LAN = tuple(ipaddress.ip_network(net) for net in (
    "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16",
))


class TransferError(Exception):
    """A safe error shown to the user, without addresses or credentials from a payload."""


def local_ipv4(value):
    try:
        addr = ipaddress.IPv4Address(value)
    except ValueError as exc:
        raise argparse.ArgumentTypeError("digite o endereço IPv4 mostrado no aparelho") from exc
    if not any(addr in net for net in LAN):
        raise argparse.ArgumentTypeError("o endereço precisa ser IPv4 de uma rede local privada")
    return str(addr)


def normalized_pin(expected):
    fingerprint = expected.replace(":", "").replace(" ", "").lower()
    if not re.fullmatch("[0-9a-f]{64}", fingerprint):
        raise TransferError("a impressão SHA-256 precisa ter 64 dígitos hexadecimais")
    return fingerprint


def trusted_context(cert_path, expected):
    with cert_path.open("rb") as file:
        raw = file.read(8193)
    if len(raw) > 8192:
        raise TransferError("arquivo de certificado muito grande")
    return context_from_pem(raw.decode("ascii"), expected)


def obtain_public_anchor(host, port, expected):
    # This first socket only retrieves a *public* certificate. It never sends
    # HTTP headers, a pairing code or a payload, and the certificate is not
    # trusted until its fingerprint matches the one compared on the phone.
    fingerprint = normalized_pin(expected)
    pem = ssl.get_server_certificate((host, port), timeout=10)
    return context_from_pem(pem, fingerprint)


def context_from_pem(pem, expected):
    fingerprint = normalized_pin(expected)
    if len(pem) > 8192:
        raise TransferError("certificado muito grande")
    pem = pem.strip()
    if not re.fullmatch(r"-----BEGIN CERTIFICATE-----\s+[A-Za-z0-9+/=\s]+-----END CERTIFICATE-----", pem):
        raise TransferError("use somente o certificado público PEM exportado pelo ReiVex")
    der = ssl.PEM_cert_to_DER_cert(pem)
    digest = hashlib.sha256(der).hexdigest()
    if not hmac.compare_digest(digest, fingerprint):
        raise TransferError("o certificado não corresponde à impressão exibida no celular")
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    ctx.minimum_version = ssl.TLSVersion.TLSv1_2
    # Use only the explicitly verified certificate, not the OS/browser roots.
    # The standard TLS verifier still checks the chain, expiration and IP SAN.
    ctx.load_verify_locations(cadata=pem)
    if hasattr(ssl, "VERIFY_X509_PARTIAL_CHAIN"):
        ctx.verify_flags |= ssl.VERIFY_X509_PARTIAL_CHAIN
    return ctx, digest


class PinnedConnection(http.client.HTTPSConnection):
    def __init__(self, host, port, context, fingerprint):
        super().__init__(host, port, context=context, timeout=25)
        self.fingerprint = fingerprint

    def connect(self):
        super().connect()
        cert = self.sock.getpeercert(binary_form=True)
        if not cert or not hmac.compare_digest(hashlib.sha256(cert).hexdigest(), self.fingerprint):
            self.close()
            raise TransferError("o aparelho apresentou um certificado diferente. Pareie novamente")
        metadata = self.sock.getpeercert()
        now = time.time()
        if not (ssl.cert_time_to_seconds(metadata["notBefore"]) <= now <=
                ssl.cert_time_to_seconds(metadata["notAfter"])):
            self.close()
            raise TransferError("o certificado local está fora da validade")


class Peer:
    def __init__(self, host, port, trust):
        self.host, self.port = host, port
        self.ctx, self.fingerprint = trust
        self.token = None

    def request(self, method, path, body=None, headers=None, authenticated=True):
        if not path.startswith("/") or path.startswith("//"):
            raise TransferError("rota de transferência inválida")
        conn = PinnedConnection(self.host, self.port, self.ctx, self.fingerprint)
        request = {"Origin": "https://%s:%d" % (self.host, self.port)}
        request.update(headers or {})
        if authenticated:
            if not self.token:
                raise TransferError("pareie o computador primeiro")
            request["Authorization"] = "Bearer " + self.token
        try:
            conn.request(method, path, body=body, headers=request)
            response = conn.getresponse()
            if not 200 <= response.status < 300:
                raise TransferError("o ReiVex recusou a ação (HTTP %d)" % response.status)
            return conn, response
        except BaseException:
            conn.close()
            raise

    def json(self, method, path, payload=None, authenticated=True):
        body = None if payload is None else json.dumps(payload).encode("utf-8")
        headers = {} if payload is None else {"Content-Type": "application/json"}
        conn, response = self.request(method, path, body, headers, authenticated)
        try:
            data = response.read(MAX_JSON + 1)
            if len(data) > MAX_JSON:
                raise TransferError("resposta do aparelho grande demais")
            obj = json.loads(data)
            if not isinstance(obj, dict):
                raise TransferError("formato de resposta inválido")
            return obj
        finally:
            conn.close()

    def pair(self, code, name):
        if not PAIR.fullmatch(code):
            raise TransferError("código de pareamento inválido")
        reply = self.json("POST", "/api/pair", {"code": code, "deviceName": name}, authenticated=False)
        token = reply.get("token")
        if not isinstance(token, str) or not re.fullmatch(r"[A-Za-z0-9_-]{32,128}", token):
            raise TransferError("o ReiVex não confirmou a sessão")
        self.token = token

    def offers(self):
        items = self.json("GET", "/api/offers").get("items")
        if not isinstance(items, list) or len(items) > 300 or not all(isinstance(x, dict) for x in items):
            raise TransferError("lista de itens inválida")
        return items

    def send_file(self, file_path):
        if not file_path.is_file():
            raise TransferError("selecione um arquivo comum")
        with file_path.open("rb") as source:
            info = os.fstat(source.fileno())
            size = info.st_size
            if not stat.S_ISREG(info.st_mode) or not 0 <= size <= MAX_FILE:
                raise TransferError("selecione um arquivo comum de até 256 MiB")
            name = quote(file_path.name, safe="")
            # Bound the stream to Content-Length even if the file grows while it is being read.
            def body():
                remaining = size
                while remaining:
                    data = source.read(min(remaining, BUFFER))
                    if not data:
                        raise TransferError("o arquivo mudou durante o envio")
                    remaining -= len(data)
                    yield data
            conn, response = self.request("POST", "/api/upload", body(), {
                "Content-Type": "application/octet-stream", "Content-Length": str(size), "X-File-Name": name,
            })
            conn.close()

    def send_text(self, value):
        content = value.encode("utf-8")
        if not value.strip() or len(content) > MAX_TEXT:
            raise TransferError("informe texto ou link de até 16 KiB")
        conn, response = self.request("POST", "/api/text", content, {"Content-Type": "text/plain; charset=utf-8"})
        conn.close()

    def fetch(self, item, destination):
        if not ITEM.fullmatch(item):
            raise TransferError("identificador de item inválido")
        ticket = self.json("POST", "/api/offers/" + item + "/ticket").get("url")
        if not isinstance(ticket, str) or not TICKET.fullmatch(ticket):
            raise TransferError("o ReiVex não enviou um endereço válido para este arquivo")
        conn, response = self.request("GET", ticket, authenticated=False)
        created = False
        try:
            length = int(response.getheader("Content-Length", "-1"))
            if not 0 <= length <= MAX_FILE:
                raise TransferError("tamanho do arquivo inválido")
            with destination.open("xb") as output:
                created = True
                remaining = length
                while remaining:
                    data = response.read(min(remaining, BUFFER))
                    if not data:
                        raise TransferError("o envio terminou antes do tamanho declarado")
                    output.write(data)
                    remaining -= len(data)
        except BaseException:
            if created:
                destination.unlink(missing_ok=True)
            raise
        finally:
            conn.close()

    def close(self):
        if self.token:
            try:
                conn, _ = self.request("POST", "/api/disconnect", b"")
                conn.close()
            finally:
                self.token = None


def interactive(peer):
    while True:
        action = input("1 Listar · 2 Receber arquivo · 3 Enviar arquivo · 4 Enviar texto · 5 Ler texto · 0 Sair: ").strip()
        if action == "0":
            return
        try:
            if action == "1":
                for item in peer.offers():
                    # Escape control characters in filenames from another device.
                    print(repr(item.get("id")), repr(item.get("kind")), repr(item.get("name")))
            elif action == "2":
                peer.fetch(input("ID do arquivo: ").strip(), Path(input("Salvar como (sem sobrescrever): ")).expanduser())
                print("Arquivo recebido.")
            elif action == "3":
                peer.send_file(Path(input("Arquivo para enviar: ")).expanduser())
                print("Arquivo enviado.")
            elif action == "4":
                peer.send_text(input("Texto ou link: "))
                print("Enviado.")
            elif action == "5":
                selected = input("ID do texto: ").strip()
                item = next((x for x in peer.offers() if x.get("id") == selected), {})
                value = item.get("text")
                print(repr(value) if isinstance(value, str) else "Texto indisponível.")
        except (TransferError, OSError, ValueError, http.client.HTTPException) as exc:
            print(str(exc) if isinstance(exc, TransferError) else "Não foi possível concluir a ação com segurança.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("endereco", type=local_ipv4)
    parser.add_argument("porta", type=int)
    parser.add_argument("--certificado", type=Path, help="PEM público opcional; a impressão é obrigatória")
    parser.add_argument("--impressao", required=True, help="SHA-256 exibida pelo telefone, não obtida pela rede")
    parser.add_argument("--nome", default="Computador")
    args = parser.parse_args()
    if not 1 <= args.porta <= 65535:
        parser.error("porta inválida")
    peer = None
    try:
        trust = (trusted_context(args.certificado, args.impressao) if args.certificado else
                 obtain_public_anchor(args.endereco, args.porta, args.impressao))
        peer = Peer(args.endereco, args.porta, trust)
        peer.pair(getpass.getpass("Código de pareamento mostrado pelo ReiVex: ").strip(), args.nome[:48])
        interactive(peer)
    except (EOFError, KeyboardInterrupt):
        return 0
    except (TransferError, OSError, ValueError, http.client.HTTPException) as exc:
        parser.exit(1, (str(exc) if isinstance(exc, TransferError) else
                        "Não foi possível verificar o certificado ou conectar ao ReiVex.") + "\n")
    finally:
        if peer is not None:
            try:
                peer.close()
            except (TransferError, OSError, ValueError, http.client.HTTPException):
                pass
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
