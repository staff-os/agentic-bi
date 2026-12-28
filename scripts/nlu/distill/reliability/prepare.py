"""复用首轮冻结的十二层学生，校准其可靠性。不读取任何验收问法。"""
import argparse
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
from pack import corpus, prepare
from model import classify_student, evaluate, identity, read, restore, support
from ms_encoder import tokenize, tensors


def main():
    import torch
    parser = argparse.ArgumentParser(description=__doc__)
    for k in ('root', 'teacher', 'prior', 'snapshot'):
        parser.add_argument(k, type=Path)
    args = parser.parse_args()
    lib = prepare(args.snapshot)
    from corpus import legacy, save
    from candidate import targets
    torch.set_num_threads(5)
    root = lib.external(args.root)
    locked = read(root / 'locked.json')
    if identity(root, args.teacher, args.prior, args.snapshot) != locked['identity']:
        raise ValueError('学生、教师或材料已变化')
    folder = root / 'review'
    folder.mkdir()
    data, dev, cal = corpus(lib)
    # 独立词面证据使用相同的训练分区，不能看历史问句或新验收题。
    weights = legacy.train([(r.lang, r.label, r.text) for r, _ in data])
    save(folder / 'lexical.json', weights)
    features = evaluate(restore(root, args.prior, 'distill12'),
                        tensors(tokenize(args.prior, 'base', [r.text for r in dev + cal]), 'cpu'))
    conf = locked['candidates']['distill12']
    prob, keep = classify_student(features, targets(dev + cal)[1], conf, support(root, 'distill12'))
    # 只保存首选及差距，和批量预测完全同构。
    from evaluate import record
    save(folder / 'development.json', dict(dev=record(prob[:len(dev)], keep[:len(dev)]),
                                            calibration=record(prob[len(dev):], keep[len(dev):])))


if __name__ == '__main__':
    main()
