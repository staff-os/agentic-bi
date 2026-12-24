export const topics = {
  REFUND: '退款金额',
  STOCK: '库存件数',
  TRADE: '交易金额或订单数',
  CONVERSION: '访客支付转化',
}
export type Topic = keyof typeof topics
export function availableTopics(unit?: string): Topic[] {
  switch (unit) {
    case 'CNY':
      return ['TRADE', 'REFUND']
    case '件':
      return ['STOCK']
    case '单':
      return ['TRADE']
    case '%':
      return ['CONVERSION']
    default:
      return []
  }
}
export const modes = { ACTIVE: '启用', SHADOW: '影子模式', OFF: '关闭' }
export type Mode = keyof typeof modes
type Setting = {
  revision: number
  mode: Mode
  previous?: Mode | null
  actor?: string
  changedAt?: string
}
export type Counts = {
  mode: Mode
  checks: number
  hits: number
  composed: number
  changed: number
  adopted: number
  rated: number
  disputed: number
}
export function rate(n: number, total: number) {
  return total ? ((n * 100) / total).toFixed(1) + '%' : '—'
}
export type Concept = {
  topic?: Topic | null
  id: string
  name: string
  metric: string
  definition: string
  source: string
  phrases: string[]
  positive: string[]
  negative: string[]
  enabled: boolean
}
export type PublishedConcept = Concept & { caliber: string; domain: string; measure: string }
export type Book = { concepts: PublishedConcept[] }
export type Proposal = {
  id: string
  generation: number
  base: number
  title: string
  author: string
  updatedAt: string
  change: string
  restoreFrom?: number | null
  candidate: Book
  state: 'DRAFT' | 'BLOCKED' | 'READY' | 'REJECTED' | 'PUBLISHED'
  runId: string
  reviewer: string
  comment: string
}
export type Version = {
  version: number
  title: string
  author: string
  reviewer: string
  createdAt: string
  proposal: string
}
export type Release = Version & { parent: number; book: Book }
export type Workspace = {
  user: string
  mode: Mode
  runtime: {
    tenant: string
    setting: Setting
    canManage: boolean
    counts: Counts[]
    configured: Pick<Concept, 'metric' | 'phrases' | 'topic'>[]
  }
  version: number
  metrics: {
    key: string
    name: string
    unit: string
    caliber: string
    domain: string
    domainName: string
  }[]
  active: Book
  proposals: Proposal[]
  history: Version[]
}
type Outcome = { pass: boolean; reason: string }
export type HintReplay = {
  id: string
  proposal: string
  by: string
  at: string
  revision: number
  permissions: number
  digest: string
  before: number
  after: number
  regressions: number
  passed: boolean
  samples: {
    metric: string
    question: string
    positive: boolean
    required: boolean
    before: Outcome
    after: Outcome
  }[]
}
export function lines(value: string) {
  return value
    .split(/[\r\n]+/)
    .map((s) => s.trim())
    .filter(Boolean)
}
export function problem(c: Concept) {
  if (!c.name.trim() || !c.metric || !c.definition.trim() || !c.source.trim())
    return '请填写名称、指标、定义和依据。'
  if (!c.phrases.length || c.phrases.length > 16) return '请填写 1–16 条短语。'
  if (c.phrases.some((s) => !/^[\p{L}\p{N}]{2,40}$/u.test(s)))
    return '短语只允许 2–40 个文字或数字。'
  if (
    !c.positive.length ||
    !c.negative.length ||
    Math.max(c.positive.length, c.negative.length) > 6
  )
    return '正例和反例各需 1–6 条。'
  for (const items of [c.phrases, [...c.positive, ...c.negative]]) {
    if (new Set(items.map((s) => s.normalize('NFKC').toLowerCase())).size !== items.length)
      return '短语或例题重复，请检查正反例是否冲突。'
  }
  if (
    c.enabled &&
    c.phrases.some(
      (phrase) =>
        !c.positive.some((q) =>
          q.normalize('NFKC').toLowerCase().includes(phrase.normalize('NFKC').toLowerCase()),
        ),
    )
  )
    return '每个触发短语至少需要一条包含该短语的正例。'
  return ''
}
export function canApprove(p: Proposal, w: Workspace, run?: HintReplay) {
  return (
    p.author !== w.user &&
    p.state === 'READY' &&
    p.base === w.version &&
    run?.passed === true &&
    run.id === p.runId &&
    run.proposal === p.id
  )
}
type Call = <T>(path: string, init?: RequestInit) => Promise<T>
export function hintApi(call: Call) {
  const root = '/api/v1/semantic/hint-'
  const proposals = root + 'proposals'
  const send = <T>(path: string, data: unknown, method = 'POST') =>
    call<T>(path, { method, body: JSON.stringify(data) })
  return {
    changeMode: (revision: number, mode: Mode) =>
      send<Setting>(root + 'mode', { revision, mode }, 'PUT'),
    rollback: (revision: number) =>
      call<Setting>(root + 'mode/rollback?revision=' + revision, { method: 'POST' }),
    workspace: () => call<Workspace>(proposals),
    detail: (id: string) => call<Proposal>(proposals + '/' + id),
    save: (base: number, concept: Concept, requestId: string, p?: Proposal) =>
      send<Proposal>(
        proposals + (p ? '/' + p.id : ''),
        { requestId, base, generation: p?.generation ?? 0, concept },
        p ? 'PUT' : 'POST',
      ),
    evaluate: (p: Proposal) =>
      call<HintReplay>(proposals + '/' + p.id + '/evaluate?generation=' + p.generation, {
        method: 'POST',
      }),
    run: (id: string) => call<HintReplay>(root + 'runs/' + id),
    review: (p: Proposal, accept: boolean, comment: string, acceptLoss: boolean) =>
      send<Proposal>(proposals + '/' + p.id + (accept ? '/publish' : '/reject'), {
        generation: p.generation,
        runId: p.runId,
        comment,
        acceptLoss,
      }),
    version: (v: number) => call<Release>(root + 'releases/' + v),
    restore: (version: number, base: number, requestId: string) =>
      send<Proposal>(root + 'releases/' + version + '/restore', { requestId, base }),
  }
}
