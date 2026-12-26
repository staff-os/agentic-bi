import { Button } from '@heroui/react'
import {
  CARDINALITIES,
  TIME_MODES,
  bindKeys,
  reference,
  referenced,
  type Catalog,
  type Relation,
  type TimeBinding,
  type Asset,
  type SourceField,
} from '../../lib/ontology'
import { Field } from '../Field'
import { BiSelect } from '../ui'

const historical = (mode: TimeBinding['mode']) => mode === 'AT_EVENT' || mode === 'AS_OF'

export function RelationFields({
  catalog,
  relation: r,
  patch,
}: {
  catalog: Catalog
  relation: Relation
  patch: (fields: Partial<Asset>) => void
}) {
  const endpoints = catalog.assets.filter((a) => a.kind !== 'RELATION')
  const source = referenced(endpoints, r.source)
  const target = referenced(endpoints, r.target)
  const left = catalog.datasets.find((d) => d.key === source?.dataset)?.fields ?? []
  const right = catalog.datasets.find((d) => d.key === target?.dataset)?.fields ?? []
  const time = r.timeBinding
  const interval = historical(time.mode)
  const lockedFrom = !interval && r.cardinality !== 'MANY_TO_ONE'
  const lockedTo = !interval && r.cardinality !== 'ONE_TO_MANY'
  function update(changes: Partial<Relation>) {
    const next = { ...r, ...changes }
    const from = referenced(endpoints, next.source)
    const to = referenced(endpoints, next.target)
    if (
      changes.source ||
      changes.target ||
      changes.cardinality ||
      (changes.timeBinding?.mode && changes.timeBinding.mode !== time.mode)
    ) {
      next.keyPairs = historical(next.timeBinding.mode)
        ? [{ from: '', to: '' }]
        : bindKeys(from, to, next.cardinality)
    }
    patch({ relation: next, domain: from?.domain ?? '' })
  }
  function endpoint(which: 'source' | 'target', id: string) {
    const asset = endpoints.find((x) => x.id === id)
    if (!asset) return
    if (which === 'source') {
      update({
        source: reference(asset),
        target:
          target?.domain === asset.domain ? r.target : { kind: 'OBJECT', id: '', revision: 0 },
        timeBinding: { mode: 'STATIC' },
      })
    } else update({ target: reference(asset), timeBinding: { mode: 'STATIC' } })
  }
  function timeField(
    label: string,
    field: 'factTime' | 'validFrom' | 'validTo',
    fields: SourceField[],
  ) {
    return (
      <Field label={label}>
        {(id) => (
          <BiSelect
            id={id}
            value={time[field] ?? ''}
            required
            onChange={(e) => update({ timeBinding: { ...time, [field]: e.target.value } })}
          >
            <option value="">请选择时间字段</option>
            {fields
              .filter((f) => f.semanticType === 'TIME')
              .map((f) => (
                <option key={f.key} value={f.key}>
                  {f.name} · {f.key}（{f.dataType}）
                </option>
              ))}
          </BiSelect>
        )}
      </Field>
    )
  }
  function keyField(
    index: number,
    side: 'from' | 'to',
    fields: SourceField[],
    locked: boolean,
    against: string | undefined,
  ) {
    return (
      <Field label={(side === 'from' ? '来源字段 ' : '目标字段 ') + (index + 1)}>
        {(id) => (
          <BiSelect
            id={id}
            value={r.keyPairs[index]?.[side] ?? ''}
            required
            disabled={locked}
            onChange={(e) => {
              update({
                keyPairs: r.keyPairs.map((p, i) =>
                  i === index
                    ? {
                        ...p,
                        ...(side === 'from' && interval ? { to: '' } : {}),
                        [side]: e.target.value,
                      }
                    : p,
                ),
              })
            }}
          >
            <option value="">选择字段</option>
            {fields
              .filter((f) => f.semanticType !== 'MEASURE')
              .map((f) => (
                <option
                  key={f.key}
                  disabled={
                    !locked && !!against && f.dataType.toLowerCase() !== against.toLowerCase()
                  }
                  value={f.key}
                >
                  {f.name} · {f.key}（{f.dataType}）
                </option>
              ))}
          </BiSelect>
        )}
      </Field>
    )
  }
  return (
    <>
      <fieldset className="min-w-0">
        <legend className="mb-2 font-semibold">关系两端</legend>
        <p className="mb-3 text-xs text-muted">
          请先发布同一业务域和数据源下的对象或事件。更换端点会重置关联键和时间归属。
        </p>
        <div className="bi-form-grid-2">
          {(['source', 'target'] as const).map((which) => {
            const isSource = which === 'source'
            return (
              <Field key={which} label={isSource ? '来源定义' : '目标定义'}>
                {(id) => (
                  <BiSelect
                    required
                    id={id}
                    value={(isSource ? source : target)?.id ?? ''}
                    disabled={!isSource && !source}
                    onChange={(e) => endpoint(which, e.target.value)}
                  >
                    <option disabled value="">
                      {r[which].id ? '原版本已失效，请重新选择' : '选择已发布定义'}
                    </option>
                    {endpoints
                      .filter((a) => isSource || a.domain === source?.domain)
                      .map((a) => (
                        <option key={a.id} value={a.id}>
                          {a.label} · {a.key} v{a.revision}
                        </option>
                      ))}
                  </BiSelect>
                )}
              </Field>
            )
          })}
          <Field label="业务域">
            {(id) => <input className="bi-input" id={id} readOnly value={source?.domain ?? ''} />}
          </Field>
          <Field label="匹配要求">
            {(id) => (
              <BiSelect
                id={id}
                value={String(r.optional)}
                onChange={(e) => update({ optional: e.target.value === 'true' })}
              >
                <option value="false">必须匹配</option>
                <option value="true">允许无匹配</option>
              </BiSelect>
            )}
          </Field>
        </div>
      </fieldset>
      {source && target && (
        <>
          <fieldset className="min-w-0">
            <legend className="mb-2 font-semibold">时间与基数</legend>
            <div className="bi-form-grid-2">
              <Field label="时间归属">
                {(id) => (
                  <BiSelect
                    id={id}
                    value={time.mode}
                    onChange={(e) => {
                      const mode = e.target.value as TimeBinding['mode']
                      update(
                        historical(mode)
                          ? {
                              timeBinding: { mode, zone: 'Asia/Shanghai', precision: 'DATE' },
                              cardinality: 'MANY_TO_ONE',
                            }
                          : { timeBinding: { mode } },
                      )
                    }}
                  >
                    {Object.entries(TIME_MODES).map(([v, label]) => (
                      <option key={v} value={v}>
                        {label}
                      </option>
                    ))}
                  </BiSelect>
                )}
              </Field>
              <Field label="关系类型">
                {(id) => (
                  <BiSelect
                    id={id}
                    value={r.cardinality}
                    disabled={interval}
                    onChange={(e) =>
                      update({ cardinality: e.target.value as Relation['cardinality'] })
                    }
                  >
                    {Object.entries(CARDINALITIES).map(([v, label]) => (
                      <option key={v} value={v}>
                        {label}
                      </option>
                    ))}
                  </BiSelect>
                )}
              </Field>
              {interval && (
                <>
                  <Field label="时间精度">
                    {(id) => (
                      <BiSelect
                        id={id}
                        value={time.precision ?? ''}
                        onChange={(e) =>
                          update({
                            timeBinding: {
                              ...time,
                              precision: e.target.value as TimeBinding['precision'],
                            },
                          })
                        }
                      >
                        <option value="DATE">日期</option>
                        <option value="TIMESTAMP">时间戳</option>
                      </BiSelect>
                    )}
                  </Field>
                  <Field label="时区">
                    {(id) => (
                      <input
                        className="bi-input"
                        id={id}
                        required
                        value={time.zone ?? ''}
                        onChange={(e) => update({ timeBinding: { ...time, zone: e.target.value } })}
                      />
                    )}
                  </Field>
                  {timeField('有效期起点（包含）', 'validFrom', right)}
                  {timeField('有效期终点（不含）', 'validTo', right)}
                  {time.mode === 'AT_EVENT' && timeField('事实时间', 'factTime', left)}
                </>
              )}
            </div>
          </fieldset>
          <fieldset className="min-w-0">
            <legend className="mb-2 font-semibold">关联键</legend>
            <p className="mb-3 text-xs text-muted">
              {interval ? '请选择自然键，时间区间另行匹配。' : '按身份字段顺序对应，类型必须一致。'}
            </p>
            {r.cardinality === 'ONE_TO_ONE' &&
              source.identityFields.length !== target.identityFields.length && (
                <p role="alert" className="notice bad">
                  两端身份字段数量不同，不能声明一对一关系。
                </p>
              )}
            {r.keyPairs.map((p, i) => (
              <div className="mb-2" key={i}>
                <div className="bi-form-grid-2">
                  {keyField(
                    i,
                    'from',
                    left,
                    lockedFrom,
                    lockedTo ? right.find((f) => f.key === p.to)?.dataType : undefined,
                  )}
                  {keyField(i, 'to', right, lockedTo, left.find((f) => f.key === p.from)?.dataType)}
                </div>
                {interval && r.keyPairs.length > 1 && (
                  <Button
                    type="button"
                    size="sm"
                    variant="ghost"
                    onPress={() => update({ keyPairs: r.keyPairs.filter((pair) => pair !== p) })}
                  >
                    移除关联键 {i + 1}
                  </Button>
                )}
              </div>
            ))}
            {interval && r.keyPairs.length < 16 && (
              <Button
                type="button"
                size="sm"
                variant="outline"
                onPress={() => update({ keyPairs: [...r.keyPairs, { from: '', to: '' }] })}
              >
                添加关联键
              </Button>
            )}
          </fieldset>
        </>
      )}
    </>
  )
}
