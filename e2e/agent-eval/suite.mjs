import { createHash } from 'node:crypto'
import { readFileSync, writeFileSync, mkdirSync, readdirSync, lstatSync } from 'node:fs'
import { resolve, relative, join, sep } from 'node:path'
import { assert, verifyLabels } from './score.mjs'

export const hash = (x) => createHash('sha256').update(x).digest('hex')
export const read = (file) => JSON.parse(readFileSync(file, 'utf8').replace(/^\uFEFF/, ''))
export const put = (file, data) =>
  writeFileSync(file, (typeof data === 'string' ? data : JSON.stringify(data, null, 2)) + '\n', {
    flag: 'wx',
    mode: 0o600,
  })
export const folder = (dir) => mkdirSync(dir, { mode: 0o700 })
export const objectHash = (x) => hash(JSON.stringify(x))
function files(dir, base = dir, index = {}) {
  for (const name of readdirSync(dir).sort()) {
    const f = join(dir, name),
      stat = lstatSync(f),
      key = relative(base, f).split(sep).join('/')
    assert(!stat.isSymbolicLink() && /^[\w./-]+$/.test(key), '附件目录包含不支持的路径')
    if (stat.isDirectory()) files(f, base, index)
    else {
      assert(
        stat.isFile() && stat.size <= 12 * 1024 * 1024 && /\.(json|png|jpg)$/i.test(name),
        '只支持脱敏 JSON 与截图',
      )
      index[key] = hash(readFileSync(f))
    }
  }
  return index
}
const allowed = [
  'incident',
  'current',
  'fixed',
  'screenshot',
  'trial',
  'deployed',
  'site',
  'admin',
  'analyst',
]
export function options(root, job) {
  const args = {}
  for (const [k, v] of Object.entries(job.args)) {
    if (k === 'target') {
      assert(typeof v === 'string' && /^[a-f0-9]{40}$/.test(v), '版本须为完整提交')
      args[k] = v
    } else {
      assert(
        allowed.includes(k) &&
          typeof v === 'string' &&
          /^[A-Za-z0-9_-]+(?:\/[\w.-]+)*$/.test(v) &&
          !v.includes('..'),
        '附件必须位于题目目录',
      )
      args[k] = resolve(root, v)
      assert(!relative(resolve(root), args[k]).startsWith('..'), '附件越界')
    }
  }
  assert(args.target, '每个问题必须固定目标提交')
  return args
}

export function suite(dir, seal = false) {
  const root = join(dir, 'inbox')
  const tasks = read(join(root, 'requests.json')),
    labels = read(join(dir, 'labels.json'))
  verifyLabels(tasks, labels)
  for (const job of tasks) {
    assert(
      typeof job.input?.summary === 'string' &&
        job.input.summary.trim() &&
        Object.keys(job).every((k) => ['id', 'input', 'args'].includes(k)),
      '工单结构错误',
    )
    options(root, job)
  }
  const lock = { files: files(root), labels: objectHash(labels) }
  const digest = objectHash(lock)
  if (seal) put(join(dir, 'lock.json'), lock)
  else
    assert(
      objectHash(read(join(dir, 'lock.json'))) === digest,
      '题目、附件或判据已变化，应创建新题集',
    )
  return { digest, root, tasks, labels }
}
