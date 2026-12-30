import { parseArgs } from 'node:util'
import { writeFileSync, mkdirSync } from 'node:fs'
import { join } from 'node:path'
import { diagnose } from './diagnose.mjs'
import { profiles, read, requireProof } from './evidence.mjs'

const options = Object.fromEntries(
  [
    'profile',
    'trial',
    'incident',
    'fixed',
    'current',
    'site',
    'target',
    'deployed',
    'admin',
    'analyst',
    'screenshot',
  ].map((k) => [k, { type: 'string' }]),
)
try {
  const { values, positionals } = parseArgs({ options, allowPositionals: true })
  requireProof(positionals.length === 2, '参数错误')
  const [file, out] = positionals
  const r = diagnose(read(file), { ...values, preflight: true })
  mkdirSync(out, { mode: 0o700 })
  const save = (name, data) =>
    writeFileSync(join(out, name), data + '\n', { flag: 'wx', mode: 0o600 })
  save('diagnosis.json', JSON.stringify(r, null, 2))
  const lines = [
    '# 智析 BI 问题诊断',
    '',
    r.state + '　' + r.next,
    '',
    r.expected || '尚未锁定复现路径',
  ]
  if (r.site)
    lines.push(
      '',
      '部署标记 ' + r.site.version + '，目标提交 ' + r.baseline + '。版本差异仅作定位线索。',
    )
  if (r.trial) lines.push('', '隔离试修复核通过。仅在旧源码副本上应用已核对的测试与修复补丁。')
  if (r.observation) lines.push('', r.observation)
  for (const [layer, e] of Object.entries(r.layers))
    lines.push('', layer + '　' + e.version + '　' + (e.status || 'HTTP ' + e.api))
  for (const w of r.warnings) lines.push('', '- ' + w)
  for (const v of r.routes || [])
    lines.push(
      '',
      '## ' + v.area,
      '',
      v.entry,
      '',
      v.expected,
      '',
      ...v.files.map((f) => '- e2e/' + f.path),
    )
  if (r.scan)
    lines.push(
      '',
      '## 同类排查范围',
      '',
      ...r.scan.locations.map(
        (f) => '- ' + f.path + (f.line ? ' L' + f.line : '') + (f.changed ? '（区间有变更）' : ''),
      ),
      '',
      '源文件有变化不能单独证明根因。',
    )
  save('diagnosis.md', lines.join('\n'))
  if (r.profile) {
    const p = profiles[r.profile]
    const follow = {
      state: r.state,
      profile: r.profile,
      target: r.baseline,
      expected: r.expected,
      tests: r.test,
      related: r.suggested,
      intakeDigest: r.intake,
      evidence: Object.fromEntries(
        Object.entries(r.layers).map(([name, e]) => [
          name,
          { version: e.version, status: e.status || e.api, evidence: e.evidence },
        ]),
      ),
      trial: r.trial,
      scope: r.scan?.locations,
      goal: r.next,
      review: ['独立对照', '同类问题', '真实环境未测范围'],
      remoteWrite: false,
    }
    save('handoff.json', JSON.stringify(follow, null, 2))
    if (
      p.module &&
      r.layers.current &&
      !['BLOCKED', 'NEED_SCOPE', 'INVESTIGATE'].includes(r.state)
    ) {
      save(
        'regression.json',
        JSON.stringify(
          {
            suite: r.profile,
            method: p.method,
            control: p.control,
            expected: 'pass',
            testDigest: r.layers.current.probe,
            source: p.source,
            related: p.related,
          },
          null,
          2,
        ),
      )
    }
  }
  console.log(r.state + '　' + r.next)
  process.exitCode = ['NEED_SCOPE', 'BLOCKED', 'INVESTIGATE'].includes(r.state)
    ? 2
    : ['REPRODUCED', 'REGRESSION', 'RELEASE_GAP'].includes(r.state)
      ? 1
      : 0
} catch {
  console.error('请核对输入 JSON、参数和新目录。用法见 docs/design/bi-triage.md。')
  process.exitCode = 2
}
