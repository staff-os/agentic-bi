// Data permissions: types of the /api/v1/permissions API and the pure helpers its pages use.

import { SENSITIVITY_LABEL } from './dataset'

export type Unmatched = 'NONE' | 'ALL'
export type MaskCode = 'FULL' | 'KEEP_ENDS' | 'FIRST_CHAR'
export type Access = 'visible' | 'masked' | 'denied'

export interface Targets {
  everyone: boolean
  users: string[]
  groups: string[]
}

export interface RowCondition {
  field: string
  values: string[] | null
  attribute: string | null
  /** 为 true 时取值不在其中才满足 */
  excluded?: boolean | null
}

/** GRANT 放行，命中的规则取并集；RESTRICT 限制，命中的每一条都必须满足 */
export type RuleMode = 'GRANT' | 'RESTRICT'

export interface RowRule {
  id: string
  name: string
  targets: Targets
  conditions: RowCondition[]
  mode?: RuleMode
}

export interface ColumnMask {
  field: string
  mask: MaskCode
}

export interface DatasetPolicy {
  rowsEnabled: boolean
  unmatched: Unmatched
  exempt: Targets
  rules: RowRule[]
  columns: ColumnMask[]
  /** 可以导出的最高字段密级，空表示不限制 */
  exportLevel?: number | null
}

/** 谁可以导出数据 */
export interface ExportSetting {
  restricted: boolean
  allowed: Targets
  version: number
  updatedBy: string | null
  updatedAt: string | null
}

export interface DatasetPermissionSummary {
  key: string
  name: string
  domain: string
  rowsEnabled: boolean
  rules: number
  masked: number
  updatedBy: string | null
  updatedAt: string | null
}

export interface PermissionField {
  key: string
  label: string
  semanticType: string
  dataType: string
  sensitivity: number
  filterable: boolean
  maskable: boolean
  values: string[]
}

export interface GlobalPolicyView {
  dimension: string
  label: string
  attribute: string
  field: string | null
}

export interface DatasetPermissions {
  key: string
  name: string
  domain: string
  fields: PermissionField[]
  global: GlobalPolicyView[]
  policy: DatasetPolicy
  version: number
  updatedBy: string | null
  updatedAt: string | null
  metrics: { key: string; name: string }[]
  attributes: string[]
}

export interface PolicyRecord {
  tenant: string
  dataset: string
  policy: DatasetPolicy
  version: number
  updatedBy: string
  updatedAt: string
}

export type Attrs = Record<string, string[]>

export interface UserGroup {
  parentId?: string | null
  id: string
  name: string
  description: string
  members: string[]
  attrs: Attrs
  clearance: number | null
  version: number
  updatedBy: string
  updatedAt: string
  /** 对应的企业用户组，单点登录时在其中任一组的人自动成为成员 */
  externalGroups?: string[]
}

export interface GroupInput {
  externalGroups?: string[]
  parentId?: string | null
  name: string
  description: string
  members: string[]
  attrs: Attrs
  clearance: number | null
}

export interface PermissionUser {
  userId: string
  name: string
  roles: string[]
  identityAttrs: Attrs
  identityClearance: number
  groups: string[]
  grantAttrs: Attrs
  grantClearance: number | null
  attrs: Attrs
  clearance: number
  seenAt: string
  /** 尚未到期的临时用户组 */
  temporary: TimedMembership[]
  /** 由企业用户组同步得到的用户组 */
  synced?: string[]
}

export interface TimedMembership {
  groupId: string
  startsAt: string
  endsAt: string
  grantedBy: string
}

/** 可以申请的期限。空值表示长期。 */
export const ACCESS_DAYS: { value: string; label: string }[] = [
  { value: '7', label: '7 天' },
  { value: '30', label: '30 天' },
  { value: '90', label: '90 天' },
  { value: '180', label: '180 天' },
  { value: '', label: '长期' },
]

/** 申请记录里的期限说明。 */
export function accessTerm(r: { days?: number | null; renewal?: boolean }): string {
  const term = r.days == null ? '长期' : `${r.days} 天`
  return r.renewal ? `续期 ${term}` : term
}

export interface RowExplanation {
  kind: string
  text: string
  restricts: boolean
}

export interface ColumnExplanation {
  field: string
  label: string
  sensitivity: number
  access: Access
  mask: string | null
}

export interface PermissionExplanation {
  user: PermissionUser
  dataset: string
  datasetName: string
  rows: RowExplanation[]
  columns: ColumnExplanation[]
  /** 能否导出，以及可以导出的最高密级 */
  export: string
}

export interface PreviewRequest {
  user: string
  dataset: string
  metric?: string
  dimension?: string
}

export const MAX_NAME = 64
export const MAX_RULES = 50
export const MAX_CONDITIONS = 10

export const MASK_LABEL: Record<MaskCode, string> = {
  FULL: '全遮盖',
  KEEP_ENDS: '保留前3后4',
  FIRST_CHAR: '保留首字',
}

export const MASK_EXAMPLE: Record<MaskCode, string> = {
  FULL: '******',
  KEEP_ENDS: '138****5678',
  FIRST_CHAR: '张**',
}

export const ACCESS_LABEL: Record<Access, string> = {
  visible: '可见',
  masked: '脱敏',
  denied: '禁止查看',
}

const ATTRIBUTE = /^[A-Za-z_][A-Za-z0-9_]{0,31}$/

/** A clearance level as it reads, e.g. "2 · 敏感". */
export function clearanceLabel(level: number | null | undefined): string {
  if (level === null || level === undefined) return '不授予'
  return `${level} · ${SENSITIVITY_LABEL[level] ?? ''}`
}

/** Splits typed values on commas, 、, semicolons and line breaks; trims and drops repeats. */
export function splitValues(text: string): string[] {
  const out: string[] = []
  for (const part of text.split(/[,，、;；\n]/)) {
    const v = part.trim()
    if (v && !out.includes(v)) out.push(v)
  }
  return out
}

/** Attributes as they read: "area：华东、华南；channel：直播". */
export function attrsLabel(attrs: Attrs): string {
  const parts = Object.entries(attrs)
    .filter(([, v]) => v.length > 0)
    .map(([k, v]) => `${k}：${v.join('、')}`)
  return parts.length ? parts.join('；') : '—'
}

/** Who a rule or the whitelist applies to, by name. */
export function targetsLabel(
  t: Targets,
  groupName: (id: string) => string,
  userName: (id: string) => string,
): string {
  if (t.everyone) return '全员'
  const parts = [
    ...t.groups.map((g) => `用户组 ${groupName(g)}`),
    ...t.users.map((u) => userName(u)),
  ]
  return parts.length ? parts.join('、') : '无'
}

/** A row condition as it reads. */
export function conditionLabel(c: RowCondition, fieldLabel: (key: string) => string): string {
  const f = fieldLabel(c.field)
  if (c.attribute) return `${f} ${c.excluded ? '不等于' : '等于'}用户属性 ${c.attribute}`
  return `${f} ${c.excluded ? '不属于' : '属于'} ${(c.values ?? []).join('、')}`
}

// ------------------------------------------------------------------ rule form

export interface ConditionForm {
  field: string
  mode: 'values' | 'attribute'
  excluded: boolean
  values: string
  attribute: string
}

export interface RuleForm {
  id: string
  name: string
  everyone: boolean
  users: string[]
  groups: string[]
  conditions: ConditionForm[]
  mode: RuleMode
}

export function newCondition(field: string): ConditionForm {
  return { field, mode: 'values', excluded: false, values: '', attribute: '' }
}

export function newRule(field: string): RuleForm {
  return {
    id: '',
    name: '',
    everyone: false,
    users: [],
    groups: [],
    conditions: [newCondition(field)],
    mode: 'GRANT',
  }
}

export function ruleForm(r: RowRule): RuleForm {
  return {
    id: r.id,
    name: r.name,
    everyone: r.targets.everyone,
    users: [...r.targets.users],
    groups: [...r.targets.groups],
    mode: r.mode ?? 'GRANT',
    conditions: r.conditions.map((c) => ({
      field: c.field,
      mode: c.attribute ? 'attribute' : 'values',
      excluded: c.excluded === true,
      values: c.attribute ? '' : (c.values ?? []).join('、'),
      attribute: c.attribute ?? '',
    })),
  }
}

/** What is wrong with a rule form, or null. */
export function ruleProblem(f: RuleForm, fields: PermissionField[]): string | null {
  if (!f.name.trim()) return '请填写规则名称'
  if (f.name.trim().length > MAX_NAME) return `规则名称不能超过 ${MAX_NAME} 个字符`
  if (!f.everyone && f.users.length === 0 && f.groups.length === 0)
    return '请选择适用对象：全员，或至少一个用户或用户组'
  if (f.conditions.length === 0) return '至少要有一个条件'
  if (f.conditions.length > MAX_CONDITIONS) return `每条规则最多 ${MAX_CONDITIONS} 个条件`
  for (const c of f.conditions) {
    const field = fields.find((x) => x.key === c.field)
    if (!field || !field.filterable) return '请为每个条件选择一个维度字段'
    if (c.mode === 'values' && splitValues(c.values).length === 0)
      return `条件「${field.label}」还没有取值`
    if (c.mode === 'attribute' && !ATTRIBUTE.test(c.attribute.trim()))
      return `条件「${field.label}」的属性名只能用字母、数字和下划线`
  }
  return null
}

export function ruleFromForm(f: RuleForm): RowRule {
  return {
    id: f.id,
    name: f.name.trim(),
    targets: f.everyone
      ? { everyone: true, users: [], groups: [] }
      : { everyone: false, users: f.users, groups: f.groups },
    mode: f.mode,
    conditions: f.conditions.map((c) =>
      c.mode === 'attribute'
        ? { field: c.field, values: null, attribute: c.attribute.trim(), excluded: c.excluded }
        : { field: c.field, values: splitValues(c.values), attribute: null, excluded: c.excluded },
    ),
  }
}

/** The policy with one field's mask set, or removed when mask is null. */
export function withMask(p: DatasetPolicy, field: string, mask: MaskCode | null): DatasetPolicy {
  const rest = p.columns.filter((c) => c.field !== field)
  return { ...p, columns: mask ? [...rest, { field, mask }] : rest }
}

/** The policy with a rule added or replaced (by id; a new rule has an empty id). */
export function withRule(p: DatasetPolicy, rule: RowRule, index: number | null): DatasetPolicy {
  if (index === null) return { ...p, rules: [...p.rules, rule] }
  return { ...p, rules: p.rules.map((r, i) => (i === index ? rule : r)) }
}

export function withoutRule(p: DatasetPolicy, index: number): DatasetPolicy {
  return { ...p, rules: p.rules.filter((_, i) => i !== index) }
}

/** Adds an id to a list once; removes it when already there. */
export function toggleId(list: string[], id: string): string[] {
  return list.includes(id) ? list.filter((x) => x !== id) : [...list, id]
}

// ------------------------------------------------------------------ group and grant forms

export interface AttrRow {
  name: string
  values: string
}

export function attrRows(attrs: Attrs): AttrRow[] {
  return Object.entries(attrs).map(([name, v]) => ({ name, values: v.join('、') }))
}

/** Rows back to attributes; rows without a name or values are dropped. */
export function attrsFromRows(rows: AttrRow[]): Attrs {
  const out: Attrs = {}
  for (const r of rows) {
    const name = r.name.trim()
    const values = splitValues(r.values)
    if (!name || values.length === 0) continue
    out[name] = [...(out[name] ?? []), ...values.filter((v) => !(out[name] ?? []).includes(v))]
  }
  return out
}

/** What is wrong with granted attribute rows, or null. */
export function attrsProblem(rows: AttrRow[]): string | null {
  for (const r of rows) {
    const name = r.name.trim()
    if (!name && !r.values.trim()) continue
    if (!ATTRIBUTE.test(name))
      return `属性名「${name}」只能用字母、数字和下划线，以字母或下划线开头`
    if (splitValues(r.values).length === 0) return `属性「${name}」还没有取值`
  }
  return null
}

export interface GroupForm {
  parentId?: string | null
  name: string
  description: string
  members: string[]
  attrs: AttrRow[]
  clearance: number | null
  /** 企业用户组，每行一个 */
  external: string
}

export function newGroup(): GroupForm {
  return {
    name: '',
    description: '',
    members: [],
    attrs: [{ name: '', values: '' }],
    clearance: null,
    external: '',
  }
}

export function groupForm(g: UserGroup): GroupForm {
  const rows = attrRows(g.attrs)
  return {
    parentId: g.parentId,
    name: g.name,
    description: g.description,
    members: [...g.members],
    attrs: rows.length ? rows : [{ name: '', values: '' }],
    clearance: g.clearance,
    external: (g.externalGroups ?? []).join('\n'),
  }
}

/** 名称里可能有逗号和斜杠，因此只按换行拆分。 */
export function externalNames(text: string): string[] {
  return [...new Set(text.split('\n').map((s) => s.trim()))].filter(Boolean)
}

export function groupProblem(f: GroupForm): string | null {
  if (!f.name.trim()) return '请填写用户组名称'
  if (f.name.trim().length > MAX_NAME) return `名称不能超过 ${MAX_NAME} 个字符`
  return attrsProblem(f.attrs)
}

export function groupInput(f: GroupForm): GroupInput {
  return {
    parentId: f.parentId,
    name: f.name.trim(),
    description: f.description.trim(),
    members: f.members,
    attrs: attrsFromRows(f.attrs),
    clearance: f.clearance,
    externalGroups: externalNames(f.external),
  }
}

/** Where each of a user's attribute values comes from, for the users table. */
export function attrSources(u: PermissionUser): { name: string; value: string; from: string }[] {
  const out: { name: string; value: string; from: string }[] = []
  for (const [name, values] of Object.entries(u.attrs)) {
    for (const v of values) {
      const from = (u.identityAttrs[name] ?? []).includes(v)
        ? '身份源'
        : (u.grantAttrs[name] ?? []).includes(v)
          ? '个人授权'
          : '用户组'
      out.push({ name, value: v, from })
    }
  }
  return out
}

export type AccessRequest = {
  id: string
  groupId: string
  groupName: string
  version: number
  applicant: string
  reason: string
  state: 'PENDING' | 'APPROVED' | 'REJECTED'
  reviewer: string | null
  createdAt: string
  /** 申请的天数，空表示长期 */
  days?: number | null
  renewal?: boolean
}

export interface GroupOption {
  id: string
  name: string
  /** 已有临时权限时为到期时间，此时申请的是续期 */
  endsAt?: string | null
}
export function departmentTree(groups: UserGroup[]) {
  const result: { group: UserGroup; path: string; depth: number }[] = []
  function visit(parent: string | null, path: string[]) {
    for (const group of groups.filter((g) => (g.parentId ?? null) === parent)) {
      const names = [...path, group.name]
      result.push({ group, path: names.join(' / '), depth: path.length })
      visit(group.id, names)
    }
  }
  visit(null, [])
  return result
}
export function addMembers(existing: string[], raw: string, known: string[]) {
  const ids = raw.split(/[\s,，、;；]+/).filter(Boolean)
  const invalid = ids.filter((id) => !known.includes(id))
  if (invalid.length) throw new Error('用户不存在：' + invalid.join('、'))
  return [...new Set([...existing, ...ids])]
}
