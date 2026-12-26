import { BusinessProfileFields } from './BusinessProfileFields'
import { Button } from '@heroui/react'
import { useState } from 'react'
import { ROLE_LABEL } from '../../lib/dataset'
import {
  KINDS,
  emptyAsset,
  changeDataset,
  reference,
  referenced,
  type Asset,
  type Catalog,
  type Draft,
  type Kind,
  type Property,
  type SourceDataset,
} from '../../lib/ontology'
import { Field } from '../Field'
import { BiSelect, BiDialog } from '../ui'
import { RelationFields } from './RelationFields'

const keyFormat = '[a-z][a-z0-9_]{0,62}'
const keyHint = '以小写字母开头，最多 63 位，可含数字和下划线。'
function toggle<T>(values: T[], item: T) {
  return values.includes(item) ? values.filter((v) => v !== item) : [...values, item]
}

export function OntologyEditor({
  catalog,
  user,
  previous,
  error,
  busy,
  close,
  save,
}: {
  catalog: Catalog
  user: string
  previous?: Draft
  error: string
  busy: boolean
  close: () => void
  save: (asset: Asset) => void
}) {
  const [a, set] = useState<Asset>(() => previous?.definition ?? emptyAsset('OBJECT', user))
  const [problem, setProblem] = useState('')
  const ds = catalog.datasets.find((d) => d.key === a.dataset)
  function patch(fields: Partial<Asset>) {
    setProblem('')
    set({ ...a, ...fields })
  }
  function submit() {
    if (!a.relation && !a.identityFields.length) return setProblem('请按顺序选择至少一个身份字段。')
    if (a.kind === 'EVENT' && !a.subjects.length)
      return setProblem('请至少选择一个已发布的主体对象。')
    if (a.subjects.some((ref) => !referenced(catalog.assets, ref)))
      return setProblem('有主体对象已变更，请移除旧引用并重新选择。')
    if (a.relation && !a.relation.keyPairs.length) return setProblem('请指定关联键。')
    if (!a.domain) return setProblem('请为定义选择可用的业务域。')
    save({ ...a, label: a.label.trim(), stewardRef: a.stewardRef.trim() })
  }
  return (
    <BiDialog
      wide
      title={previous ? '编辑定义' : '新建定义'}
      onClose={close}
      subtitle="草稿经校验、提交和另一位管理员审批后才能发布。"
      footer={
        <>
          <Button type="button" variant="outline" size="sm" isDisabled={busy} onPress={close}>
            取消
          </Button>
          <Button type="submit" form="ontology-definition" size="sm" isDisabled={busy}>
            保存草稿
          </Button>
        </>
      }
    >
      <form
        id="ontology-definition"
        className="flex flex-col gap-5 text-sm"
        onSubmit={(e) => {
          e.preventDefault()
          submit()
        }}
      >
        <fieldset className="min-w-0" disabled={busy}>
          <legend className="mb-3 font-semibold">基本信息</legend>
          <div className="bi-form-grid-2">
            <Field label="类型">
              {(id) => (
                <BiSelect
                  id={id}
                  disabled={!!previous}
                  value={a.kind}
                  onChange={(e) => {
                    setProblem('')
                    set({
                      ...emptyAsset(e.target.value as Kind, a.stewardRef),
                      label: a.label,
                      key: a.key,
                    })
                  }}
                >
                  {Object.entries(KINDS).map(([kind, label]) => (
                    <option key={kind} value={kind}>
                      {label}
                    </option>
                  ))}
                </BiSelect>
              )}
            </Field>
            <Field label="名称">
              {(id) => (
                <input
                  className="bi-input"
                  required
                  maxLength={128}
                  id={id}
                  value={a.label}
                  onChange={(e) => patch({ label: e.target.value })}
                />
              )}
            </Field>
            <Field label="标识" hint={previous ? '创建后不可修改。' : keyHint}>
              {(id, msg) => (
                <input
                  className="bi-input"
                  required
                  readOnly={!!previous}
                  id={id}
                  value={a.key}
                  pattern={keyFormat}
                  title={keyHint}
                  aria-describedby={msg}
                  onChange={(e) => patch({ key: e.target.value })}
                />
              )}
            </Field>
            <Field label="负责人">
              {(id) => (
                <input
                  className="bi-input"
                  required
                  maxLength={128}
                  id={id}
                  value={a.stewardRef}
                  onChange={(e) => patch({ stewardRef: e.target.value })}
                />
              )}
            </Field>
          </div>
        </fieldset>
        {a.relation ? (
          <RelationFields catalog={catalog} relation={a.relation} patch={patch} />
        ) : (
          <>
            <fieldset className="min-w-0" disabled={busy}>
              <legend className="mb-3 font-semibold">数据来源</legend>
              <div className="bi-form-grid-2">
                <Field label="数据集" hint="更换数据集将清空身份、属性、主体和指标选择。">
                  {(id, msg) => (
                    <BiSelect
                      id={id}
                      required
                      aria-describedby={msg}
                      value={a.dataset ?? ''}
                      onChange={(e) =>
                        patch(
                          changeDataset(
                            a,
                            catalog.datasets.find((d) => d.key === e.target.value),
                          ),
                        )
                      }
                    >
                      <option value="">请选择已发布数据集</option>
                      {catalog.datasets.map((d) => (
                        <option key={d.key} value={d.key}>
                          {d.name} · {d.key}
                        </option>
                      ))}
                    </BiSelect>
                  )}
                </Field>
                <Field label="业务域">
                  {(id) => <input id={id} className="bi-input" readOnly value={a.domain} />}
                </Field>
                <Field label="粒度" hint="一条记录代表什么，例如一笔回款。">
                  {(id, msg) => (
                    <input
                      className="bi-input"
                      id={id}
                      aria-describedby={msg}
                      required
                      maxLength={256}
                      value={a.grain ?? ''}
                      onChange={(e) => patch({ grain: e.target.value })}
                    />
                  )}
                </Field>
                {a.kind === 'EVENT' && (
                  <Field label="发生时间">
                    {(id) => (
                      <BiSelect
                        id={id}
                        required
                        value={a.occurredAt ?? ''}
                        onChange={(e) => patch({ occurredAt: e.target.value })}
                      >
                        <option value="">选择时间字段</option>
                        {ds?.fields
                          .filter((f) => f.semanticType === 'TIME')
                          .map((f) => (
                            <option key={f.key} value={f.key}>
                              {f.name} · {f.key}
                            </option>
                          ))}
                      </BiSelect>
                    )}
                  </Field>
                )}
              </div>
            </fieldset>
            {ds && (
              <>
                <fieldset className="min-w-0" disabled={busy}>
                  <legend className="mb-2 font-semibold">身份字段</legend>
                  <p className="mb-3 text-xs text-muted wrap-anywhere">
                    按选择顺序组成唯一标识。{a.identityFields.join(' + ')}
                  </p>
                  <div className="bi-choice-group">
                    {ds.fields
                      .filter((f) => f.semanticType !== 'MEASURE')
                      .map((f) => (
                        <label key={f.key} className="bi-choice max-w-full">
                          <input
                            type="checkbox"
                            checked={a.identityFields.includes(f.key)}
                            onChange={() =>
                              patch({ identityFields: toggle(a.identityFields, f.key) })
                            }
                          />
                          <span className="whitespace-normal wrap-anywhere">
                            {f.name} · {f.key}
                          </span>
                        </label>
                      ))}
                  </div>
                </fieldset>
                {a.kind === 'EVENT' && (
                  <fieldset className="min-w-0" disabled={busy}>
                    <legend className="mb-2 font-semibold">主体对象</legend>
                    {!catalog.assets.some((x) => x.kind === 'OBJECT' && x.domain === a.domain) && (
                      <p className="text-xs text-muted">请先在这个业务域发布至少一个对象。</p>
                    )}
                    <div className="bi-choice-group">
                      {catalog.assets
                        .filter((x) => x.kind === 'OBJECT' && x.domain === a.domain)
                        .map((x) => {
                          const current = a.subjects.find(
                            (s) => s.id === x.id && s.revision === x.revision,
                          )
                          return (
                            <label className="bi-choice max-w-full" key={x.id}>
                              <input
                                type="checkbox"
                                checked={!!current}
                                onChange={() =>
                                  patch({
                                    subjects: current
                                      ? a.subjects.filter((s) => s !== current)
                                      : [...a.subjects.filter((s) => s.id !== x.id), reference(x)],
                                  })
                                }
                              />
                              <span className="whitespace-normal wrap-anywhere">
                                {x.label} · {x.key} v{x.revision}
                              </span>
                            </label>
                          )
                        })}
                      {a.subjects
                        .filter((s) => !referenced(catalog.assets, s))
                        .map((ref) => (
                          <Button
                            key={ref.id}
                            type="button"
                            size="sm"
                            variant="outline"
                            onPress={() => patch({ subjects: a.subjects.filter((s) => s !== ref) })}
                          >
                            移除已失效的主体版本 v{ref.revision}
                          </Button>
                        ))}
                    </div>
                  </fieldset>
                )}
                <Properties
                  ds={ds}
                  properties={a.properties}
                  set={(properties) => patch({ properties })}
                />
                <BusinessProfileFields asset={a} set={(profile) => patch({ profile })} />
                {ds.metrics.length > 0 && (
                  <fieldset className="min-w-0" disabled={busy}>
                    <legend className="mb-2 font-semibold">关联指标（选填）</legend>
                    <div className="bi-choice-group">
                      {ds.metrics.map((m) => (
                        <label key={m.key} className="bi-choice max-w-full">
                          <input
                            type="checkbox"
                            checked={a.metricRefs.includes(m.key)}
                            onChange={() => patch({ metricRefs: toggle(a.metricRefs, m.key) })}
                          />
                          <span className="whitespace-normal wrap-anywhere">
                            {m.name} · {m.key}
                          </span>
                        </label>
                      ))}
                    </div>
                  </fieldset>
                )}
              </>
            )}
          </>
        )}
        {(problem || error) && (
          <p role="alert" className="notice bad">
            {problem || error}
          </p>
        )}
      </form>
    </BiDialog>
  )
}

function Properties({
  ds,
  properties,
  set,
}: {
  ds: SourceDataset
  properties: Property[]
  set: (properties: Property[]) => void
}) {
  return (
    <fieldset className="min-w-0">
      <legend className="mb-2 font-semibold">业务属性（选填）</legend>
      {properties.map((p, index) => {
        function update(value: Partial<Property>) {
          set(properties.map((prop) => (p === prop ? { ...p, ...value } : prop)))
        }
        return (
          <fieldset className="mb-3 min-w-0 rounded-lg border border-separator p-3" key={index}>
            <legend className="px-1 text-xs text-muted">属性 {index + 1}</legend>
            <div className="bi-form-grid-2">
              <Field label="绑定字段">
                {(id) => (
                  <BiSelect
                    id={id}
                    value={p.field}
                    required
                    onChange={(e) => {
                      const f = ds.fields.find((v) => v.key === e.target.value)
                      if (f)
                        update({
                          field: f.key,
                          semanticType: f.semanticType,
                          id: f.key,
                          role: f.name ?? '',
                          unit: null,
                        })
                    }}
                  >
                    <option value="" disabled>
                      选择字段
                    </option>
                    {ds.fields.map((f) => (
                      <option key={f.key} value={f.key}>
                        {f.name} · {f.key}（{ROLE_LABEL[f.semanticType]}）
                      </option>
                    ))}
                  </BiSelect>
                )}
              </Field>
              <Field label="属性标识">
                {(id) => (
                  <input
                    className="bi-input"
                    required
                    id={id}
                    pattern={keyFormat}
                    title={keyHint}
                    value={p.id}
                    onChange={(e) => update({ id: e.target.value })}
                  />
                )}
              </Field>
              <Field label="业务含义">
                {(id) => (
                  <input
                    className="bi-input"
                    required
                    maxLength={64}
                    id={id}
                    value={p.role}
                    onChange={(e) => update({ role: e.target.value })}
                  />
                )}
              </Field>
              <Field label={p.semanticType === 'MEASURE' ? '单位' : '单位（选填）'}>
                {(id) => (
                  <input
                    className="bi-input"
                    maxLength={32}
                    required={p.semanticType === 'MEASURE'}
                    id={id}
                    value={p.unit ?? ''}
                    onChange={(e) => update({ unit: e.target.value || null })}
                  />
                )}
              </Field>
            </div>
            <Button
              type="button"
              size="sm"
              variant="ghost"
              className="mt-2"
              onPress={() => set(properties.filter((prop) => p !== prop))}
            >
              移除属性 {index + 1}
            </Button>
          </fieldset>
        )
      })}
      <Button
        type="button"
        size="sm"
        variant="outline"
        onPress={() =>
          set([...properties, { id: '', role: '', field: '', semanticType: 'DIMENSION' }])
        }
      >
        添加属性
      </Button>
    </fieldset>
  )
}
