import { createHash } from 'node:crypto'
import { readFileSync } from 'node:fs'
import { join } from 'node:path'
import { execFileSync } from 'node:child_process'
import { fileURLToPath } from 'node:url'
import { checkBundle } from '../verify/bundle.mjs'
import { judge } from '../verify/evidence.mjs'

export const repo = fileURLToPath(new URL('../..', import.meta.url))
export const read = (file) => JSON.parse(readFileSync(file, 'utf8').replace(/^\uFEFF/, ''))
export const profiles = read(new URL('profiles.json', import.meta.url))
export const hash = (bytes) => createHash('sha256').update(bytes).digest('hex')
// 批量评测仅复用完整提交号对应的查询，分支名、工作区和部署状态始终重读。
const immutable = new Map()
export function git(...args) {
  const cacheable =
    (args[0] === 'show' && /^[a-f0-9]{40}:/.test(args[1])) ||
    (args[0] === 'rev-parse' &&
      args[1] === '--verify' &&
      /^[a-f0-9]{40}\^\{commit\}$/.test(args[2])) ||
    (args[0] === 'merge-base' &&
      args[1] === '--is-ancestor' &&
      args.slice(2).every((v) => /^[a-f0-9]{40}$/.test(v)))
  const id = JSON.stringify(args)
  if (cacheable && immutable.has(id)) return immutable.get(id)
  const data = execFileSync('git', args, {
    cwd: repo,
    encoding: 'utf8',
    stdio: ['ignore', 'pipe', 'ignore'],
    maxBuffer: 8 * 1024 * 1024,
  }).replaceAll('\r\n', '\n')
  if (cacheable && immutable.size < 256 && data.length < 256000) immutable.set(id, data)
  return data
}
export function requireProof(ok, message) {
  if (!ok) throw Error(message)
}
export function revision(sha) {
  requireProof(typeof sha === 'string' && /^[a-f0-9]{40}$/.test(sha), '须提供完整提交号')
  requireProof(git('rev-parse', '--verify', sha + '^{commit}').trim() === sha, '版本未核实')
  return sha
}
export const failure = {
  precision: 'rounded_001',
  ranking: 'limit_as_total',
  formula: 'empty_cache_accepted',
  stream: 'subscriber_aborted',
  projection: 'missing_initial_record',
  dispatch: 'async_denied',
}
const validHash = (v) => typeof v === 'string' && /^[0-9a-f]{64}$/.test(v)
const methodDigest = (source, name) => {
  const start = source.indexOf('    void ' + name + '(')
  const end = source.indexOf('\n    }', start)
  requireProof(start >= 0 && end > start, '未能绑定回归方法')
  return hash(source.slice(start, end + 6))
}

// 历史缺陷版可能没有回归用例，测试方法对齐当前仓库，生产代码对齐被测提交。
function backendRecord(dir, key, p, manifest, version) {
  const bytes = readFileSync(join(dir, key + '.json'))
  requireProof(hash(bytes) === manifest.files[key], '验收摘要不一致')
  const e = JSON.parse(bytes)
  const java = p.module + '/src/test/java/' + p.test.replaceAll('.', '/') + '.java'
  const tests = readFileSync(join(repo, 'backend', java), 'utf8').replaceAll('\r\n', '\n')
  requireProof(
    e.suite === key &&
      e.layer === 'backend' &&
      e.exit === manifest.exit &&
      validHash(e.xml) &&
      Number.isSafeInteger(e.finished) &&
      e.finished > 0 &&
      e.finished <= Date.now() + 300000,
    '后端记录无效',
  )
  for (const part of ['method', 'control']) {
    requireProof(
      e[part].name === p[part] && e[part].digest === methodDigest(tests, p[part]),
      '验收方法与仓库不匹配',
    )
  }
  requireProof(e.control.signal === 'pass' && e.siblings[key] === e.method.signal, '对照未通过')
  const signals = Object.entries(e.siblings)
  requireProof(
    p.related.every((id) => Object.hasOwn(e.siblings, id)) &&
      signals.every(
        ([id, v]) => profiles[id]?.test === p.test && (v === 'pass' || v === failure[id]),
      ),
    '运行状态或异常类型不匹配',
  )
  requireProof(hash(git('show', version + ':' + p.source)) === e.source, '被测源码与提交不符')
  return {
    version,
    layer: e.layer,
    probe: hash(e.method.digest + e.control.digest),
    source: e.source,
    signal: e.method.signal,
    status: e.method.signal === 'pass' ? 'PASS' : 'FAIL',
    siblings: e.siblings,
    finished: e.finished,
    evidence: hash(bytes),
    xml: e.xml,
  }
}
// Maven 退出码属于整轮执行。逐条验证所有测试类，不能让其他类的已知失败掩盖本类结果。
function backend(dir, key) {
  const manifest = read(join(dir, 'run.json'))
  const version = revision(manifest.version)
  requireProof(Object.hasOwn(manifest.files, key), '清单缺少目标专项')
  const records = new Map()
  for (const id of Object.keys(manifest.files)) {
    requireProof(Object.hasOwn(profiles, id) && profiles[id].module, '清单含未知专项')
    records.set(id, backendRecord(dir, id, profiles[id], manifest, version))
  }
  for (const [id, row] of records) {
    for (const [other, signal] of Object.entries(row.siblings)) {
      const related = records.get(other)
      requireProof(
        related && related.xml === row.xml && related.signal === signal,
        '同类报告不一致或缺失',
      )
    }
  }
  const failed = [...records.values()].some((r) => r.status === 'FAIL')
  requireProof(manifest.exit === (failed ? 1 : 0), '整轮退出码与已验证信号不一致')
  return records.get(key)
}
export function observation(dir, key) {
  requireProof(Object.hasOwn(profiles, key), '没有该专项')
  const p = profiles[key]
  if (p.module) return backend(dir, key)
  const r = checkBundle(dir)
  requireProof(
    r.suite === key &&
      validHash(r.probe) &&
      r.layer === (key === 'choice' ? 'demo' : 'gateway-simulation') &&
      r.status === judge(key, r.data, r.run) &&
      ['PASS', 'FAIL'].includes(r.status),
    '浏览器验收不完整',
  )
  const version = revision(r.version)
  const localProbe = createHash('sha256')
  for (const file of ['probe.feature', 'probe.steps.ts', 'evidence.mjs', 'run.mjs', 'bundle.mjs'])
    localProbe.update(hash(readFileSync(join(repo, 'e2e', 'verify', file))))
  requireProof(localProbe.digest('hex') === r.probe, '需使用当前验收程序重新采集')
  return {
    version,
    status: r.status,
    layer: r.layer,
    probe: r.probe,
    source: hash(git('show', version + ':' + p.source)),
    artifacts: r.artifacts,
    finished: Date.parse(r.finished),
    evidence: hash(readFileSync(join(dir, 'report.json'))),
    signal: r.status === 'PASS' ? 'pass' : key === 'choice' ? 'asked_again' : 'missing_entry',
  }
}

export function deployment(file) {
  const d = read(file)
  revision(d.version)
  requireProof(
    d.confirmed === d.version &&
      /^index-[\w-]+\.js$/.test(d.asset) &&
      validHash(d.index) &&
      validHash(d.jar) &&
      Number.isSafeInteger(d.captured) &&
      d.captured <= Date.now() + 300000 &&
      Math.abs(Date.now() - d.captured) < 24 * 3600 * 1000,
    '部署标记不稳定或快照超期',
  )
  return { version: d.version, asset: d.asset, jar: d.jar, index: d.index, captured: d.captured }
}

export function portal(dir, d, role) {
  const r = read(join(dir, 'report.json'))
  const admin = role === 'admin'
  requireProof(
    r.layer === 'staffos' &&
      r.status === 'PASS' &&
      r.stage === 'complete' &&
      r.identityConfirmed === true &&
      r.role === role &&
      r.version === d.version &&
      r.asset === d.asset &&
      r.withoutToken === true &&
      r.visible === admin &&
      r.api === (admin ? 200 : 403) &&
      Date.parse(r.started) <= Date.parse(r.finished) &&
      Date.parse(r.finished) <= Date.now() + 300000 &&
      Math.abs(Date.parse(r.finished) - d.captured) < 24 * 3600 * 1000,
    '门户身份、版本、时效或验收不符合',
  )
  if (admin)
    requireProof(
      r.overview === true && hash(readFileSync(join(dir, 'entry.png'))) === r.screenshot,
      '管理员证据缺失',
    )
  return { role, api: r.api, visible: r.visible, finished: r.finished, version: r.version }
}
