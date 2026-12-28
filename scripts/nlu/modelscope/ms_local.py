"""在本机检查开发集表示并生成校准或盲测特征，服务器不读取这些盲测输入。"""
import argparse
import json
from pathlib import Path
import time

import torch
from safetensors.torch import load_file, save_file

from ms_encoder import Encoder, NAMES, digest, encode, tensors, tokenize
from ms_materials import prepare


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('name', choices=NAMES)
    parser.add_argument('root', type=Path)
    parser.add_argument('snapshot', type=Path)
    parser.add_argument('--inputs', type=Path)
    parser.add_argument('--threads', type=int, default=5)
    args = parser.parse_args()
    torch.set_num_threads(args.threads)
    lib = prepare(args.snapshot)
    root = lib.external(args.root)
    name = args.name
    data = json.loads((root / 'data.json').read_text())
    folder = root / ('run-' + name)
    tag = 'cal' if args.inputs is None else 'blind'
    path = root / (tag + '-' + name + '.safetensors')
    if path.exists():
        raise FileExistsError('请保留首测，使用新目录重复实验')
    if args.inputs is None:
        training, dev, cal = lib.partitions()
        if len(training) != data['n'] or len(dev) != data['dev'] or len(cal) != data['cal']:
            raise ValueError('材料版本变化')
        texts = [x.text for x in dev + cal]
    else:
        lock = json.loads((root / 'locked.json').read_text())
        if lock['inputs'] != digest(args.inputs):
            raise ValueError('题面已变化')
        from corpus import blind
        _, items = blind(args.inputs)
        texts = [r.text for r in items]
    start = time.monotonic()
    net = Encoder(root, name)
    parts = tensors(tokenize(root, name, texts), 'cpu')
    if args.inputs is None:
        originals = json.loads((root / (name + '-tokens.json')).read_text())
        if originals['ids'][data['n']:data['n'] + len(dev)] != tokenize(root, name, texts[:len(dev)])['ids']:
            raise ValueError('服务器和本机开发集分词不一致')
    table = {'frozen': encode(net, parts, 16)}
    if name == 'base':
        net.load_delta(load_file(str(folder / 'top.safetensors')))
        table['tuned'] = encode(net, parts, 16)
    if args.inputs is None:
        server = load_file(str(folder / 'features.safetensors'))
        parity = {}
        for key, values in table.items():
            original = server[key][data['n']:data['n'] + len(dev)]
            cosine = torch.nn.functional.cosine_similarity(values[:len(dev)], original)
            parity[key] = float(cosine.min())
            if not torch.isfinite(cosine).all() or parity[key] < .999:
                raise ValueError(f'跨设备偏差 {parity}')
        lib.save(root / ('parity-' + name + '.json'), parity)
    if any(not torch.isfinite(v).all() for v in table.values()):
        raise ValueError('表示异常')
    save_file(table, str(path), metadata={'sha256': digest(args.inputs or root / 'data.json')})
    print(name, tag, len(texts), 'seconds', round(time.monotonic() - start, 3))


if __name__ == '__main__':
    main()
