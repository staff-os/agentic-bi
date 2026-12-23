import { describe, expect, it } from 'vitest'
import {
  ACCESS_LABEL,
  MASK_EXAMPLE,
  MASK_LABEL,
  attrSources,
  attrsFromRows,
  attrsLabel,
  attrsProblem,
  clearanceLabel,
  conditionLabel,
  groupForm,
  groupInput,
  groupProblem,
  newCondition,
  newGroup,
  newRule,
  ruleForm,
  ruleFromForm,
  ruleProblem,
  splitValues,
  targetsLabel,
  toggleId,
  withMask,
  withRule,
  withoutRule,
  type DatasetPolicy,
  type PermissionField,
  type PermissionUser,
  type RowRule,
} from './permissions'

const FIELDS: PermissionField[] = [
  {
    key: 'channel',
    label: '渠道',
    semanticType: 'dimension',
    dataType: 'varchar',
    sensitivity: 0,
    filterable: true,
    maskable: true,
    values: ['直播', '搜索'],
  },
  {
    key: 'pay_amount',
    label: '支付金额',
    semanticType: 'measure',
    dataType: 'decimal',
    sensitivity: 1,
    filterable: false,
    maskable: false,
    values: [],
  },
]

const POLICY: DatasetPolicy = {
  rowsEnabled: true,
  unmatched: 'NONE',
  exempt: { everyone: false, users: [], groups: [] },
  rules: [],
  columns: [],
}

describe('labels', () => {
  it('reads clearance, attributes, targets and conditions', () => {
    expect(clearanceLabel(2)).toBe('2 · 敏感')
    expect(clearanceLabel(null)).toBe('不授予')
    expect(clearanceLabel(undefined)).toBe('不授予')
    expect(attrsLabel({ area: ['华东', '华南'], channel: ['直播'], empty: [] })).toBe(
      'area：华东、华南；channel：直播',
    )
    expect(attrsLabel({})).toBe('—')
    const g = (id: string) => (id === 'g1' ? '直播运营' : id)
    const u = (id: string) => `${id} 名`
    expect(targetsLabel({ everyone: true, users: ['a'], groups: [] }, g, u)).toBe('全员')
    expect(targetsLabel({ everyone: false, users: ['bob'], groups: ['g1'] }, g, u)).toBe(
      '用户组 直播运营、bob 名',
    )
    expect(targetsLabel({ everyone: false, users: [], groups: [] }, g, u)).toBe('无')
    const f = (k: string) => (k === 'channel' ? '渠道' : k)
    expect(conditionLabel({ field: 'channel', values: ['直播', '搜索'], attribute: null }, f)).toBe(
      '渠道 属于 直播、搜索',
    )
    expect(conditionLabel({ field: 'channel', values: null, attribute: 'channel' }, f)).toBe(
      '渠道 等于用户属性 channel',
    )
    expect(
      conditionLabel({ field: 'channel', values: ['直播'], attribute: null, excluded: true }, f),
    ).toBe('渠道 不属于 直播')
    expect(
      conditionLabel({ field: 'channel', values: null, attribute: 'channel', excluded: true }, f),
    ).toBe('渠道 不等于用户属性 channel')
    expect(conditionLabel({ field: 'x', values: null, attribute: null }, f)).toBe('x 属于 ')
    expect(MASK_LABEL.KEEP_ENDS).toBe('保留前3后4')
    expect(MASK_EXAMPLE.FIRST_CHAR).toBe('张**')
    expect(ACCESS_LABEL.denied).toBe('禁止查看')
  })

  it('splits typed values', () => {
    expect(splitValues(' 直播，搜索、推荐;直播\n线下 ')).toEqual(['直播', '搜索', '推荐', '线下'])
    expect(splitValues(' , ')).toEqual([])
  })
})

describe('rule forms', () => {
  it('round-trip rules and check them', () => {
    const rule: RowRule = {
      id: 'r1',
      name: '直播组',
      targets: { everyone: false, users: ['bob'], groups: ['g1'] },
      conditions: [
        { field: 'channel', values: ['直播'], attribute: null, excluded: true },
        { field: 'channel', values: null, attribute: 'channel', excluded: false },
      ],
      mode: 'RESTRICT',
    }
    // 之前保存的规则没有类型和排除标记
    const old = ruleForm({
      id: 'r0',
      name: '旧规则',
      targets: { everyone: true, users: [], groups: [] },
      conditions: [{ field: 'channel', values: ['直播'], attribute: null }],
    })
    expect(old.mode).toBe('GRANT')
    expect(old.conditions[0]?.excluded).toBe(false)
    const form = ruleForm(rule)
    expect(form.conditions[1]?.mode).toBe('attribute')
    expect(ruleProblem(form, FIELDS)).toBeNull()
    expect(ruleFromForm(form)).toEqual(rule)
    expect(ruleFromForm({ ...form, everyone: true }).targets).toEqual({
      everyone: true,
      users: [],
      groups: [],
    })

    const fresh = newRule('channel')
    expect(ruleProblem(fresh, FIELDS)).toBe('请填写规则名称')
    expect(ruleProblem({ ...fresh, name: 'x'.repeat(65) }, FIELDS)).toContain('不能超过')
    expect(ruleProblem({ ...fresh, name: 'a' }, FIELDS)).toContain('适用对象')
    const named = { ...fresh, name: 'a', everyone: true }
    expect(ruleProblem(named, FIELDS)).toBe('条件「渠道」还没有取值')
    expect(ruleProblem({ ...named, conditions: [] }, FIELDS)).toBe('至少要有一个条件')
    expect(
      ruleProblem(
        { ...named, conditions: Array.from({ length: 11 }, () => newCondition('channel')) },
        FIELDS,
      ),
    ).toContain('最多')
    expect(ruleProblem({ ...named, conditions: [newCondition('pay_amount')] }, FIELDS)).toContain(
      '维度字段',
    )
    expect(
      ruleProblem(
        {
          ...named,
          conditions: [{ ...newCondition('channel'), mode: 'attribute', attribute: '1x' }],
        },
        FIELDS,
      ),
    ).toContain('属性名')
  })

  it('edits policies', () => {
    const rule = ruleFromForm({ ...newRule('channel'), name: 'a', everyone: true })
    const one = withRule(POLICY, rule, null)
    expect(one.rules).toHaveLength(1)
    const renamed = withRule(one, { ...rule, name: 'b' }, 0)
    expect(renamed.rules[0]?.name).toBe('b')
    expect(withoutRule(renamed, 0).rules).toEqual([])
    const masked = withMask(POLICY, 'phone', 'FULL')
    expect(withMask(masked, 'phone', 'KEEP_ENDS').columns).toEqual([
      { field: 'phone', mask: 'KEEP_ENDS' },
    ])
    expect(withMask(masked, 'phone', null).columns).toEqual([])
    expect(toggleId(['a'], 'b')).toEqual(['a', 'b'])
    expect(toggleId(['a', 'b'], 'a')).toEqual(['b'])
  })
})

describe('group forms', () => {
  it('check names and attributes', () => {
    const fresh = newGroup()
    expect(groupProblem(fresh)).toBe('请填写用户组名称')
    expect(groupProblem({ ...fresh, name: 'x'.repeat(65) })).toContain('不能超过')
    expect(groupProblem({ ...fresh, name: '华南支援' })).toBeNull()
    expect(attrsProblem([{ name: 'bad name', values: 'a' }])).toContain('只能用字母')
    expect(attrsProblem([{ name: 'area', values: ' ' }])).toBe('属性「area」还没有取值')
    expect(attrsProblem([{ name: ' ', values: '' }])).toBeNull()
  })

  it('round-trip groups and merge attribute rows', () => {
    const g = {
      id: 'g1',
      name: '华南支援',
      description: '支援',
      members: ['alice'],
      attrs: { area: ['华南'] },
      clearance: 2,
      version: 1,
      updatedBy: 'ada',
      updatedAt: '2026-12-16T00:00:00Z',
    }
    const form = groupForm(g)
    expect(groupInput(form)).toEqual({
      name: '华南支援',
      description: '支援',
      members: ['alice'],
      attrs: { area: ['华南'] },
      clearance: 2,
      externalGroups: [],
    })
    const mapped = groupForm({ ...g, externalGroups: ['cn=数据,ou=研发', '/销售'] })
    expect(mapped.external).toBe('cn=数据,ou=研发\n/销售')
    expect(groupInput({ ...mapped, external: ' /销售 \n\n/销售\n/研发' }).externalGroups).toEqual([
      '/销售',
      '/研发',
    ])
    expect(groupForm({ ...g, attrs: {} }).attrs).toEqual([{ name: '', values: '' }])
    expect(
      attrsFromRows([
        { name: 'area', values: '华南、华北' },
        { name: 'area', values: '华北，西南' },
        { name: '', values: 'x' },
        { name: 'channel', values: '' },
      ]),
    ).toEqual({ area: ['华南', '华北', '西南'] })
  })

  it('tells where each attribute value comes from', () => {
    const u: PermissionUser = {
      userId: 'alice',
      name: '华东分析师',
      roles: ['analyst'],
      identityAttrs: { area: ['华东'] },
      identityClearance: 1,
      groups: ['g1'],
      grantAttrs: { channel: ['直播'] },
      grantClearance: null,
      attrs: { area: ['华东', '华南'], channel: ['直播'] },
      clearance: 1,
      seenAt: '2026-12-16T00:00:00Z',
      temporary: [],
    }
    expect(attrSources(u)).toEqual([
      { name: 'area', value: '华东', from: '身份源' },
      { name: 'area', value: '华南', from: '用户组' },
      { name: 'channel', value: '直播', from: '个人授权' },
    ])
  })
})
