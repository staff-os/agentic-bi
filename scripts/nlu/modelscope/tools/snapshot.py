"""在可联网的准备环境下载或离线复核模型快照。严格限制到清单中的数据文件。"""
import argparse
import hashlib
import json
from pathlib import Path
from urllib.parse import urlencode, quote
from urllib.request import urlopen


def verify(path, info):
    if path.stat().st_size != info['size']:
        raise ValueError('大小不一致 ' + path.name)
    with path.open('rb') as stream:
        if hashlib.file_digest(stream, 'sha256').hexdigest() != info['sha256']:
            raise ValueError('摘要不一致 ' + path.name)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('root', type=Path)
    parser.add_argument('--download', action='store_true')
    args = parser.parse_args()
    root = args.root.resolve()
    folder = Path(__file__).resolve().parent.parent
    if root.is_relative_to(folder.parents[2]):
        raise ValueError('请使用仓库外的独立目录')
    sources = json.loads((folder / 'sources.json').read_text(encoding='utf8'))
    for repo, entries in sources.items():
        dataset = repo.startswith('datasets/')
        for file, info in entries.items():
            path = (root if dataset else root / repo.split('/')[-1]) / file
            if not path.resolve().is_relative_to(root) or Path(file).name != file:
                raise ValueError('清单路径无效')
            if args.download and not path.exists():
                path.parent.mkdir(exist_ok=True, parents=True)
                kind = repo if dataset else 'models/' + repo
                query = urlencode({'Revision': 'master', 'FilePath': file})
                url = 'https://www.modelscope.cn/api/v1/' + quote(kind) + '/repo?' + query
                temp = path.with_name(path.name + '.part')
                # 清单中的哈希才是验收依据。上游更新后中止，不自动使用新版本。
                with urlopen(url, timeout=120) as response, temp.open('xb') as out:
                    remaining = info['size']
                    while remaining:
                        buf = response.read(min(1024 * 1024, remaining))
                        if not buf:
                            break
                        out.write(buf)
                        remaining -= len(buf)
                    if response.read(1):
                        raise ValueError('超出锁定大小')
                verify(temp, info)
                temp.rename(path)
            verify(path, info)
            print(repo, file, '通过')


if __name__ == '__main__':
    main()
