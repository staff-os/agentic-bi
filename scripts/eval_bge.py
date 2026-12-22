"""仅供本机回归使用的中文向量接口。模型目录在仓库外，禁止在此处写入问句。"""

import argparse
import hashlib
import json
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

import numpy as np
import onnxruntime as ort
from tokenizers import Tokenizer


def load(directory):
    weights = directory / "model_quantized.onnx"
    if hashlib.sha256(weights.read_bytes()).hexdigest() != (
        "15b717c382bcb518ba457b93ea6850ede7f4f1cd8937454aa06972366cd19bcc"
    ):
        raise ValueError("请使用验证记录指定的量化权重")
    tokenizer = Tokenizer.from_file(str(directory / "tokenizer.json"))
    tokenizer.enable_truncation(max_length=256)
    tokenizer.enable_padding()
    config = ort.SessionOptions()
    config.intra_op_num_threads = 3
    config.inter_op_num_threads = 1
    session = ort.InferenceSession(str(weights), config, providers=["CPUExecutionProvider"])

    def embed(texts):
        tokens = tokenizer.encode_batch(texts)
        inputs = {
            key: np.asarray([getattr(t, field) for t in tokens], dtype=np.int64)
            for key, field in [("input_ids", "ids"), ("attention_mask", "attention_mask"),
                               ("token_type_ids", "type_ids")]
        }
        values = session.run(None, inputs)[0][:, 0, :]
        return values / np.linalg.norm(values, axis=1, keepdims=True)

    return embed


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *args):
        pass

    def do_POST(self):
        size = int(self.headers.get("Content-Length", "0"))
        if self.path != "/v1/embeddings" or not 0 < size <= 1000000:
            self.send_error(400)
            return
        request = json.loads(self.rfile.read(size))
        texts = request.get("input")
        if not isinstance(texts, list) or not 1 <= len(texts) <= 32:
            self.send_error(400)
            return
        vectors = self.server.embed(texts)
        payload = json.dumps({"data": [
            {"index": i, "embedding": row.tolist()} for i, row in enumerate(vectors)
        ]}).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("directory", type=Path)
    parser.add_argument("--port", type=int, default=18367)
    args = parser.parse_args()
    with ThreadingHTTPServer(("127.0.0.1", args.port), Handler) as server:
        server.embed = load(args.directory)
        print("BGE ready", server.server_address, flush=True)
        server.serve_forever()
