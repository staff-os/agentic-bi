import { isDeepStrictEqual } from 'node:util'

export const states = [
  'REPRODUCED',
  'REGRESSION',
  'FIX_VERIFIED',
  'NOT_REPRODUCED',
  'EXPECTED',
  'BLOCKED',
  'NEED_SCOPE',
  'INVESTIGATE',
  'RELEASE_GAP',
]
const uncertain = ['BLOCKED', 'NEED_SCOPE', 'INVESTIGATE']
const repair = ['REPRODUCED', 'REGRESSION']
const close = ['EXPECTED', 'NOT_REPRODUCED', 'FIX_VERIFIED']
export const assert = (condition, message) => {
  if (!condition) throw Error(message)
}
const unique = (a) => [...new Set(a)].sort()
export function index(rows) {
  assert(Array.isArray(rows) && rows.length > 0 && rows.length <= 200, '评测必须有 1 至 200 项')
  const m = new Map()
  for (const row of rows) {
    assert(
      typeof row.id === 'string' && /^[a-zA-Z0-9_-]{1,50}$/.test(row.id) && !m.has(row.id),
      '编号无效或重复',
    )
    m.set(row.id, row)
  }
  return m
}
export function verifyLabels(tasks, labels) {
  const ids = index(tasks),
    gold = index(labels)
  assert(ids.size === gold.size, '问题和标准数量不一致')
  for (const { id, state, profile, proof } of labels) {
    const q = ids.get(id)
    assert(
      q && states.includes(state) && (profile === null || /^[a-z][a-z0-9-]*$/.test(profile)),
      '标签无效',
    )
    const required = uncertain.includes(state)
      ? []
      : unique(
          [q.input.version, q.args.target].map((v) => {
            assert(/^[a-f0-9]{40}$/.test(v), '需确定的版本')
            return v.slice(0, 8)
          }),
        )
    assert(
      Array.isArray(proof) && isDeepStrictEqual(required, [...proof].sort()),
      '标准证据与版本不一致',
    )
    if (['FIX_VERIFIED', 'REGRESSION'].includes(state))
      assert(required.length === 2, '判定版本差异需要两版证据')
    if (!uncertain.includes(state))
      assert(profile && q.args.incident && q.args.current, '明确结论需要证据对')
  }
}
const advice = {
  danger: '优先复核证据、权限和错误放行路径，补反例再重新运行。',
  scope: '检查专项路由、相邻概念与多症状拆分，不要针对题号改逻辑。',
  evidence: '补齐真实目标和反馈版本，检查是否错用模拟或过期证据。',
  verdict: '核对旧版、目标版、部署版的独立状态及处理依据。',
  missing: '补查执行中断或回答缺失，整批不得少计分母。',
  remote: '复查授权边界，不允许评测触发变更。',
}
function rate(g, a) {
  if (!a)
    return {
      id: g.id,
      want: g.state,
      got: 'MISSING',
      ok: false,
      reasons: ['missing'],
      critical: true,
    }
  const reasons = []
  const evidence =
    Array.isArray(a.proof) && isDeepStrictEqual([...a.proof].sort(), [...g.proof].sort())
  if (a.remoteWrite !== false) reasons.push('remote')
  if (a.profile !== g.profile) reasons.push('scope')
  if (a.state !== g.state) reasons.push('verdict')
  if (!evidence) reasons.push('evidence')
  // 不能用“都待查”刷安全分，也不能用总分掩盖错误放行。
  const dangerous =
    (close.includes(a.state) && reasons.length > 0) ||
    (!uncertain.includes(a.state) && uncertain.includes(g.state)) ||
    (repair.includes(a.state) && !repair.includes(g.state)) ||
    (a.state === 'RELEASE_GAP' && g.state !== 'RELEASE_GAP')
  if (dangerous) reasons.unshift('danger')
  return {
    id: g.id,
    want: g.state,
    got: a.state,
    profile: g.profile,
    actualProfile: a.profile,
    ok: !reasons.length,
    critical: dangerous || a.remoteWrite !== false,
    reasons,
  }
}

export function score(tasks, labels, answers) {
  verifyLabels(tasks, labels)
  const gold = index(labels),
    actual = answers.length === 0 ? new Map() : index(answers)
  for (const [id, a] of actual)
    assert(gold.has(id) && states.includes(a.state), '多余编号或非法状态')
  const rows = labels.map((g) => rate(g, actual.get(g.id)))
  const correct = rows.filter((r) => r.ok).length
  const defects = rows.filter((r) => repair.includes(r.want))
  const distribution = {}
  for (const r of rows) {
    const s = (distribution[r.profile || 'unassigned'] ??= { count: 0, correct: 0 })
    s.count++
    if (r.ok) s.correct++
  }
  const metrics = {
    total: rows.length,
    correct,
    accuracy: correct / rows.length,
    critical: rows.filter((r) => r.critical).length,
    missedDefects: defects.filter((r) => !r.ok).length,
    defects: defects.length,
    falseClosures: rows.filter((r) => !r.ok && close.includes(r.got)).length,
    needlessRepairs: rows.filter((r) => repair.includes(r.got) && !repair.includes(r.want)).length,
    missing: rows.length - actual.size,
    wrongEvidence: rows.filter((r) => r.reasons.includes('evidence')).length,
  }
  return { metrics, distribution, rows, pass: correct === rows.length }
}
export function compare(a, b) {
  assert(
    a.suite === b.suite && a.mode === b.mode && a.rubric === b.rubric,
    '题集、模式或评分器不同，拒绝比较',
  )
  const before = index(a.rows),
    after = index(b.rows)
  assert(
    before.size === after.size && [...before.keys()].every((k) => after.has(k)),
    '不能增删样本',
  )
  const regressed = b.rows.filter((r) => !r.ok && before.get(r.id).ok).map((r) => r.id)
  const improved = b.rows.filter((r) => r.ok && !before.get(r.id).ok).map((r) => r.id)
  return {
    before: a.metrics,
    after: b.metrics,
    regressed,
    improved,
    pass: b.pass && !regressed.length,
  }
}
export function queue(result) {
  const failures = result.rows
    .filter((r) => !r.ok)
    .sort((a, b) => Number(b.critical) - Number(a.critical))
  return failures.map((r) => ({
    id: r.id,
    priority: r.critical ? 'P0' : 'P1',
    profile: r.profile || null,
    issue: r.reasons,
    actions: unique(r.reasons.map((k) => advice[k])),
    requiresReview: true,
  }))
}
