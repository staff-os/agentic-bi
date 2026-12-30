import { readFileSync } from 'node:fs'
import { join } from 'node:path'
import { isDeepStrictEqual } from 'node:util'
import { git, hash, profiles, read, requireProof, failure } from './evidence.mjs'

// 试修沿用旧提交号，另核对补丁和逐文件摘要，避免误认已经切换或发布。
export function confirmTrial(dir, key, incident, fixed) {
  const p = profiles[key],
    doc = read(join(dir, 'trial.json'))
  requireProof(
    p.module &&
      fixed?.status === 'PASS' &&
      incident.status === 'FAIL' &&
      doc.status === 'VERIFIED_IN_ISOLATION' &&
      doc.base === incident.version &&
      doc.candidate === fixed.version &&
      git('rev-parse', fixed.version + '^').trim() === incident.version,
    '试修提交不匹配',
  )
  const keys = [key, ...p.related]
  requireProof(
    Array.isArray(doc.cases) && isDeepStrictEqual([...doc.cases].sort(), [...keys].sort()),
    '试修缺关联用例',
  )
  const diff = (paths) =>
    hash(git('diff', '--no-ext-diff', '--no-textconv', doc.base, doc.candidate, '--', ...paths))
  const test = 'backend/' + p.module + '/src/test/java/' + p.test.replaceAll('.', '/') + '.java'
  requireProof(
    doc.patch === diff(keys.map((k) => profiles[k].source)) && doc.regression === diff([test]),
    '补丁与提交不一致',
  )
  for (const stage of ['before', 'after']) {
    const path = join(dir, stage)
    const manifest = read(join(path, 'run.json'))
    const old = stage === 'before'
    requireProof(
      manifest.version === doc.base && manifest.mode === 'run' && manifest.exit === (old ? 1 : 0),
      '试修运行状态错误',
    )
    for (const k of keys) {
      const file = join(path, k + '.json'),
        r = read(file)
      const expected = hash(
        git('show', (old ? doc.base : doc.candidate) + ':' + profiles[k].source),
      )
      requireProof(
        hash(readFileSync(file)) === manifest.files[k] &&
          r.source === expected &&
          r.suite === k &&
          r.exit === manifest.exit &&
          r.control.signal === 'pass' &&
          r.method.signal === (old ? failure[k] : 'pass') &&
          r.method.name === profiles[k].method &&
          r.control.name === profiles[k].control &&
          (k !== key || hash(r.method.digest + r.control.digest) === incident.probe),
        '试修复核失败',
      )
    }
  }
  return { status: doc.status, patch: doc.patch, regression: doc.regression, cases: keys }
}
