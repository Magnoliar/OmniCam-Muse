#!/usr/bin/env python3
"""Local unauthenticated HTTP(S) proxy that forwards to the upstream proxy in
$HTTPS_PROXY / $HTTP_PROXY, adding its Proxy-Authorization header.

Java tools (sdkmanager, Gradle downloads of the wrapper) cannot send Basic
credentials through a CONNECT tunnel without extra configuration, so
build_linux.sh points them at this relay instead. The credentials never leave
the environment of this process (nothing is written to disk).

Usage: proxy_relay.py <port-file>   (binds 127.0.0.1:<random>, writes the port)
"""
import base64
import os
import socket
import sys
import threading
import urllib.parse


def upstream():
    raw = os.environ.get("HTTPS_PROXY") or os.environ.get("https_proxy") \
        or os.environ.get("HTTP_PROXY") or os.environ.get("http_proxy")
    u = urllib.parse.urlparse(raw)
    auth = None
    if u.username:
        cred = f"{urllib.parse.unquote(u.username)}:{urllib.parse.unquote(u.password or '')}"
        auth = "Basic " + base64.b64encode(cred.encode()).decode()
    return u.hostname, u.port or 80, auth


UP_HOST, UP_PORT, UP_AUTH = upstream()


def pipe(a, b):
    try:
        while True:
            d = a.recv(65536)
            if not d:
                break
            b.sendall(d)
    except OSError:
        pass
    finally:
        for s in (a, b):
            try:
                s.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass


def read_head(sock):
    buf = b""
    while b"\r\n\r\n" not in buf:
        d = sock.recv(4096)
        if not d:
            return None, b""
        buf += d
        if len(buf) > 65536:
            return None, b""
    head, rest = buf.split(b"\r\n\r\n", 1)
    return head, rest


def handle(client):
    try:
        head, rest = read_head(client)
        if head is None:
            client.close()
            return
        lines = head.split(b"\r\n")
        lines = [l for l in lines if not l.lower().startswith(b"proxy-authorization:")]
        if UP_AUTH:
            lines.insert(1, b"Proxy-Authorization: " + UP_AUTH.encode())
        up = socket.create_connection((UP_HOST, UP_PORT), timeout=60)
        up.settimeout(None)
        up.sendall(b"\r\n".join(lines) + b"\r\n\r\n" + rest)
        t = threading.Thread(target=pipe, args=(up, client), daemon=True)
        t.start()
        pipe(client, up)
    except OSError:
        try:
            client.close()
        except OSError:
            pass


def main():
    srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    srv.bind(("127.0.0.1", 0))
    srv.listen(128)
    with open(sys.argv[1], "w") as f:
        f.write(str(srv.getsockname()[1]))
    while True:
        c, _ = srv.accept()
        threading.Thread(target=handle, args=(c,), daemon=True).start()


if __name__ == "__main__":
    main()
