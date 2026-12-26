import type { Role } from './dataset'

export const KINDS = { OBJECT: '对象', EVENT: '事件', RELATION: '关系' }
export const STATES = {
  DRAFT: '草稿',
  REVIEWABLE: '校验通过',
  SUBMITTED: '待审批',
  APPROVED: '待发布',
  REJECTED: '已退回',
  PUBLISHED: '已发布',
}
export const CARDINALITIES = { MANY_TO_ONE: '多对一', ONE_TO_ONE: '一对一', ONE_TO_MANY: '一对多' }
export const TIME_MODES = {
  STATIC: '固定关系',
  VERSION_KEY: '版本键',
  AT_EVENT: '按发生时间',
  AS_OF: '按观察时点',
}
export type Kind = keyof typeof KINDS
export type AssetRef = { id: string; revision: number; kind: Kind }
type Named = { key: string; name: string }
export interface SourceField extends Named {
  semanticType: Role
  dataType: string
}
export interface SourceDataset extends Named {
  domain: string
  grain: string
  fields: SourceField[]
  metrics: Named[]
}
export interface Property {
  id: string
  field: string
  semanticType: Role
  role: string
  unit?: string | null
}
export interface TimeBinding {
  mode: keyof typeof TIME_MODES
  factTime?: string | null
  validFrom?: string | null
  validTo?: string | null
  precision?: 'DATE' | 'TIMESTAMP' | null
  zone?: string | null
}
export interface Relation {
  source: AssetRef
  target: AssetRef
  keyPairs: { from: string; to: string }[]
  cardinality: keyof typeof CARDINALITIES
  optional: boolean
  timeBinding: TimeBinding
}
export interface BusinessProfile {
  namespace: string
  timeRole: string
  calendar: string
  zone: string
  currency?: string | null
  stateProperty?: string | null
  allowedCodes: string[]
  terminalCodes: string[]
  transitions: string[]
}
export const ADVICE_TYPES = {
  OBJECT: '对象',
  PROPERTY: '属性',
  EVENT: '事件',
  RELATION: '关系',
  METRIC: '指标公式',
  CONCEPT: '业务词义',
}
export interface Advice {
  candidateId: string
  kind: keyof typeof ADVICE_TYPES
  label: string
  key: string
  basis: string
  assumption: string
  counterexample: string
  verification: string
  unit?: string
}
export interface Adoption {
  kind: Advice['kind']
  reference: string
  draft?: Draft | null
}

export interface Asset extends AssetRef {
  profile?: BusinessProfile | null
  key: string
  label: string
  domain: string
  stewardRef: string
  dataset?: string | null
  identityFields: string[]
  grain?: string | null
  properties: Property[]
  occurredAt?: string | null
  subjects: AssetRef[]
  metricRefs: string[]
  relation?: Relation | null
}
export interface Draft {
  id: string
  rev: number
  definition: Asset
  state: keyof typeof STATES
  author: string
  canReview: boolean
}
export interface Catalog {
  assets: Asset[]
  drafts: Draft[]
  datasets: SourceDataset[]
}

export const reference = ({ id, revision, kind }: AssetRef): AssetRef => ({ id, revision, kind })
export function referenced(assets: Asset[], ref: AssetRef) {
  return assets.find((a) => a.id === ref.id && a.revision === ref.revision && a.kind === ref.kind)
}

export function emptyAsset(kind: Kind, stewardRef: string): Asset {
  return {
    id: '',
    revision: 0,
    kind,
    key: '',
    label: '',
    domain: '',
    stewardRef,
    identityFields: [],
    properties: [],
    subjects: [],
    metricRefs: [],
    ...(kind === 'RELATION'
      ? {
          relation: {
            source: { kind: 'OBJECT', id: '', revision: 0 },
            target: { kind: 'OBJECT', id: '', revision: 0 },
            keyPairs: [],
            cardinality: 'MANY_TO_ONE',
            optional: false,
            timeBinding: { mode: 'STATIC' },
          },
        }
      : {}),
  }
}

// 引用不跟随目录更新。用户显式更换数据集时清空所有依赖原字段的选择。
export function changeDataset(a: Asset, ds?: SourceDataset): Asset {
  return {
    ...a,
    domain: ds?.domain ?? '',
    dataset: ds?.key ?? '',
    grain: ds?.grain ?? '',
    identityFields: [],
    properties: [],
    profile: null,
    metricRefs: [],
    subjects: [],
    occurredAt: null,
  }
}

// 固定一端的身份字段顺序，另一端由管理员逐项指定，避免按显示名称猜测关联。
export function bindKeys(
  source: Asset | undefined,
  target: Asset | undefined,
  cardinality: Relation['cardinality'],
) {
  const from = cardinality === 'MANY_TO_ONE' ? undefined : source?.identityFields
  const to = cardinality === 'ONE_TO_MANY' ? undefined : target?.identityFields
  return Array.from({ length: Math.max(from?.length ?? 0, to?.length ?? 0) }, (_, i) => ({
    from: from?.[i] ?? '',
    to: to?.[i] ?? '',
  }))
}

export type Transition = 'validate' | 'submit' | 'approve' | 'reject' | 'publish'
export function ontologyApi(call: <T>(path: string, init?: RequestInit) => Promise<T>) {
  const prefix = '/api/v1/ontology'
  const path = (id: string, draft?: Draft) =>
    prefix + (draft ? '/drafts/' : '/datasets/') + encodeURIComponent(id)

  return {
    advice: (id: string, draft?: Draft) =>
      call<Advice[]>(path(id, draft) + '/suggestions', {
        method: 'POST',
        body: JSON.stringify({ rev: draft?.rev ?? 0 }),
      }),
    adopt: (
      id: string,
      draft: Draft | undefined,
      selected: Advice,
      fields: Record<string, string>,
    ) =>
      call<Adoption>(path(id, draft) + '/adopt', {
        method: 'POST',
        body: JSON.stringify({
          ...fields,
          candidateId: selected.candidateId,
          expectedRev: draft?.rev ?? 0,
          confirmed: true,
        }),
      }),
    catalog: () => call<Catalog>(prefix + '/catalog'),
    save: (definition: Asset, previous?: Draft) =>
      call<Draft>(prefix + '/drafts' + (previous ? '/' + encodeURIComponent(previous.id) : ''), {
        method: previous ? 'PUT' : 'POST',
        body: JSON.stringify({ definition, expectedRev: previous?.rev }),
      }),
    transition: (draft: Draft, action: Transition) => {
      const review = action === 'approve' || action === 'reject'
      return call<Draft>(
        `${prefix}/bundles/${encodeURIComponent(draft.id)}/${review ? 'review' : action}`,
        {
          method: 'POST',
          body: JSON.stringify({
            expectedRev: draft.rev,
            approved: review ? action === 'approve' : undefined,
          }),
        },
      )
    },
  }
}
