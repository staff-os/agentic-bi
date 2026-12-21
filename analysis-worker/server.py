"""计算进程没有网络接口，只监听专用卷中的 Unix 套接字。"""
import json
import os
import pathlib
import signal
import socketserver
import sys

sys.path.insert(0, "/app")
from analytics import analyze

SOCKET = pathlib.Path("/ipc/analysis.sock")


def timeout(signum, frame):
    raise TimeoutError("计算超时")


class Handler(socketserver.StreamRequestHandler):
    def handle(self):
        self.connection.settimeout(3)
        signal.alarm(4)
        try:
            raw = self.rfile.readline(16385)
            if len(raw) > 16384 or not raw.endswith(b"\n"):
                raise ValueError("请求过长")
            data = analyze(json.loads(raw))
            reply = json.dumps(data, allow_nan=False).encode()
        except (ValueError, TypeError, OverflowError, RecursionError):
            reply = b'{"error":"invalid"}'
        except TimeoutError:
            reply = b'{"error":"timeout"}'
        finally:
            signal.alarm(0)
        self.wfile.write(reply+b"\n")


if __name__ == "__main__":
    signal.signal(signal.SIGALRM, timeout)
    os.umask(0o007)
    if SOCKET.is_socket():
        SOCKET.unlink()
    with socketserver.UnixStreamServer(str(SOCKET), Handler) as server:
        server.serve_forever()
