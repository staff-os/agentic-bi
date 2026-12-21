FROM python:3.12-slim-bookworm
WORKDIR /app
RUN mkdir /ipc && chown 65534:65534 /ipc
COPY analytics.py server.py ./
USER 65534:65534
HEALTHCHECK --interval=15s --timeout=4s --retries=3 CMD ["python","-I","-B","-c","import socket; s=socket.socket(socket.AF_UNIX); s.connect('/ipc/analysis.sock'); s.sendall(b'{}\\n'); assert b'invalid' in s.recv(128)"]
ENTRYPOINT ["python","-I","-B","-S","/app/server.py"]
