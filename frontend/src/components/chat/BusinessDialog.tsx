import { Button } from '@heroui/react'
import { useEffect, useRef, useState } from 'react'
import { api } from '../../lib/api'
import {
  commonGroups,
  alignedPaths,
  type QueryPilots,
  type FactGrain,
  type FactCalculation,
  type BusinessCatalog,
  type BusinessSelection,
  type ObjectCard,
  type ValueOption,
  type Prepared,
} from '../../lib/business'
import { BusinessPreview } from './BusinessChoiceCard'
import { KINDS, TIME_MODES } from '../../lib/ontology'
import { BiDialog, BiSelect } from '../ui'
import { Field } from '../Field'

export default function BusinessDialog({
  session,
  datasets,
  catalog,
  close,
  done,
}: {
  session: string
  datasets: string[]
  catalog: BusinessCatalog
  close: () => void
  done: () => void
}) {
  const [source, setSource] = useState('')
  const [metric, setMetric] = useState('')
  const [other, setOther] = useState('')
  const [second, setSecond] = useState('')
  const [path, setPath] = useState('')
  const [peerPath, setPeerPath] = useState('')
  const [grain, setGrain] = useState<FactGrain | ''>('')
  const [calculation, setCalculation] = useState<FactCalculation | ''>('')
  const [pilots, setPilots] = useState<QueryPilots>()
  const [text, setText] = useState('')
  const [writing, setWriting] = useState(false)
  const pending = useRef(false)
  useEffect(() => {
    let current = true
    api.business.settings().then(
      (data) => {
        if (current) setPilots(data)
      },
      () => {
        if (current) setPilots(undefined)
      },
    )
    return () => {
      current = false
    }
  }, [])
  const [group, setGroup] = useState('')
  const [filter, setFilter] = useState('')
  const [asOf, setAsOf] = useState('')
  const [values, setValues] = useState<ValueOption[]>()
  const [value, setValue] = useState('')
  const [start, setStart] = useState('')
  const [end, setEnd] = useState('')
  const [busy, setBusy] = useState(false)
  const [preview, setPreview] = useState<Prepared>()
  const [error, setError] = useState('')
  const objects = catalog.objects
  const selected = objects.find((o) => o.ref.id === source)
  const peer = objects.find((o) => o.ref.id === other)
  const link = catalog.paths.find((l) => l.ref.id === path)
  const routes = catalog.paths.filter((l) => l.source.id === source)
  const dims = commonGroups(selected ? (peer ? [selected, peer] : [selected]) : [])
  const cross = !!(pilots?.multiFact && pilots.temporal)
  const peerRoutes = link && peer ? alignedPaths(catalog.paths, link, peer) : []
  const peerLink = peerRoutes.find((r) => r.ref.id === peerPath)
  const choices = link
    ? link.groups.filter((g) => !peer || peerLink?.groups.some((d) => d.key === g.key))
    : dims
  const showTime = link?.mode === 'AS_OF'
  const ready =
    selected &&
    metric &&
    start &&
    end &&
    start <= end &&
    (!other || second) &&
    (!showTime || asOf) &&
    (!(other && link) || peerLink) &&
    (!(link || (other && !pilots?.multiFact)) || group)
  const options = (list: ObjectCard[]) =>
    list.map((o) => (
      <option key={o.ref.id} value={o.ref.id}>
        {o.label} · {o.key} · v{o.ref.revision}
      </option>
    ))
  const reset = () => {
    setValues(undefined)
    setValue('')
    setError('')
    setPreview(undefined)
  }
  const clear = () => {
    reset()
    setGroup('')
    setFilter('')
    setAsOf('')
    setPeerPath('')
    setCalculation('')
    setGrain('')
  }
  const request = (): BusinessSelection => {
    if (!selected) throw new Error('请选择业务对象')
    const measures = [{ asset: selected.ref, metric }]
    if (peer) measures.push({ asset: peer.ref, metric: second })
    return {
      session,
      datasets,
      measures,
      groupKey: group || null,
      relation: link && !peer ? link.ref : null,
      relations: link && peerLink ? [link.ref, peerLink.ref] : [],
      calculation: peer && calculation ? calculation : null,
      grain: grain || null,
      asOf: showTime ? asOf : null,
      filterKey: filter || null,
      option: value || null,
      start,
      end,
    }
  }
  async function send(stage: 'values' | 'prepare' | 'run') {
    if (pending.current) return
    pending.current = true
    setBusy(true)
    setError('')
    try {
      if (stage === 'values') {
        setValue('')
        setValues(await api.business.values({ ...request(), option: null }))
      }
      if (stage === 'prepare')
        setPreview(
          writing
            ? await api.business.interpret(session, text.trim(), datasets)
            : await api.business.prepare(request()),
        )
      if (stage === 'run' && preview) {
        await api.business.execute(session, preview.id, datasets)
        done()
        close()
      }
    } catch (e) {
      reset()
      setError(e instanceof Error ? e.message : '核对未完成，请重新选择')
    } finally {
      pending.current = false
      setBusy(false)
    }
  }
  return (
    <BiDialog
      title={pilots?.businessChatMode === 'ACTIVE' ? '高级查询' : '对象问数'}
      busy={busy}
      wide
      onClose={close}
      subtitle="只显示你能使用的定义。选择明确的指标、时间和分组，确认后再取数。"
      footer={
        <>
          <Button
            variant="secondary"
            size="sm"
            isDisabled={busy}
            onPress={() => (preview ? reset() : close())}
          >
            {preview ? '调整条件' : '取消'}
          </Button>
          <Button
            size="sm"
            isDisabled={
              busy || (!preview && (writing ? !text.trim() : !ready || (!!filter && !value)))
            }
            onPress={() => void send(preview ? 'run' : 'prepare')}
          >
            {busy ? '处理中…' : preview ? '确认取数' : '核对条件'}
          </Button>
        </>
      }
    >
      {preview ? (
        <div className="flex flex-col gap-3 text-sm">
          <BusinessPreview title={preview.title} descriptions={preview.descriptions} />
          {!writing && value && <p>筛选取值：{values?.find((v) => v.id === value)?.label}</p>}
          <p className="text-muted">
            条件只在本会话内有效，五分钟后需要重新确认。
            {!writing && other && '两份事实按各自的时间角色汇总，不推断跨表转化率。'}
          </p>
        </div>
      ) : (
        <>
          {pilots?.businessChatMode !== 'ACTIVE' && (pilots?.multiFact || pilots?.temporal) && (
            <div className="bi-choice-group mb-4" role="radiogroup" aria-label="对象问数方式">
              <label className="bi-choice">
                <input
                  type="radio"
                  name="object-method"
                  disabled={busy}
                  checked={!writing}
                  onChange={() => {
                    reset()
                    setWriting(false)
                  }}
                />
                手动选择
              </label>
              <label className="bi-choice">
                <input
                  type="radio"
                  name="object-method"
                  disabled={busy}
                  checked={writing}
                  onChange={() => {
                    reset()
                    setWriting(true)
                  }}
                />
                按问句预览
              </label>
            </div>
          )}
          {writing ? (
            <Field
              label="对象问题"
              hint="使用已发布的指标名或别名，明确统计日期。按历史属性分组时请说明发生时归属或观察日期。需要筛选成员时请手动选择。"
            >
              {(id, h) => (
                <textarea
                  id={id}
                  aria-describedby={h}
                  disabled={busy}
                  className="bi-input h-auto"
                  rows={4}
                  maxLength={320}
                  value={text}
                  onChange={(e) => {
                    reset()
                    setText(e.target.value)
                  }}
                  placeholder="例如：上月按区域看收款金额和退款金额"
                />
              )}
            </Field>
          ) : (
            <>
              <div className="bi-form-grid-2">
                <Field label="业务对象或事件">
                  {(id) => (
                    <BiSelect
                      id={id}
                      value={source}
                      onChange={(e) => {
                        clear()
                        setSource(e.target.value)
                        setMetric('')
                        setPath('')
                        setOther('')
                        setSecond('')
                      }}
                    >
                      <option value="">请选择定义</option>
                      {options(objects)}
                    </BiSelect>
                  )}
                </Field>
                <Field label="查询指标">
                  {(id) => (
                    <BiSelect
                      id={id}
                      disabled={!selected}
                      value={metric}
                      onChange={(e) => {
                        reset()
                        setMetric(e.target.value)
                      }}
                    >
                      <option value="">请选择已绑定指标</option>
                      {selected?.metrics.map((m) => (
                        <option value={m.key} key={m.key}>
                          {m.name} · {m.key}
                        </option>
                      ))}
                    </BiSelect>
                  )}
                </Field>
              </div>
              {selected && (
                <>
                  <p className="my-3 text-sm text-muted">
                    {KINDS[selected.ref.kind]} · {selected.grain} · {selected.timeRole}{' '}
                    {selected.properties.join('、')}
                    {!selected.metrics.length && '。尚未绑定可查询的指标。'}
                  </p>
                  <fieldset className="mb-4" disabled={busy}>
                    <legend className="mb-2 font-semibold">分析范围</legend>
                    <div className="bi-form-grid-2">
                      <Field label="开始日期">
                        {(id) => (
                          <input
                            id={id}
                            type="date"
                            value={start}
                            onChange={(e) => {
                              reset()
                              setStart(e.target.value)
                            }}
                          />
                        )}
                      </Field>
                      <Field label="结束日期">
                        {(id) => (
                          <input
                            id={id}
                            type="date"
                            min={start}
                            value={end}
                            onChange={(e) => {
                              reset()
                              setEnd(e.target.value)
                            }}
                          />
                        )}
                      </Field>
                      {routes.length > 0 && (!peer || cross) && (
                        <Field label="关联路径" hint="仅启用通过数据校验的路径。">
                          {(id, h) => (
                            <BiSelect
                              id={id}
                              aria-describedby={h}
                              value={path}
                              onChange={(e) => {
                                clear()
                                setPath(e.target.value)
                              }}
                            >
                              <option value="">只查本对象</option>
                              {routes
                                .filter(
                                  (r) => !peer || alignedPaths(catalog.paths, r, peer).length > 0,
                                )
                                .map((r) => (
                                  <option key={r.ref.id} value={r.ref.id}>
                                    {r.label} · {TIME_MODES[r.mode]}
                                  </option>
                                ))}
                            </BiSelect>
                          )}
                        </Field>
                      )}
                      {showTime && (
                        <Field label="观察时点">
                          {(id) => (
                            <input
                              id={id}
                              type={link?.precision === 'DATE' ? 'date' : 'datetime-local'}
                              value={asOf}
                              onChange={(e) => {
                                reset()
                                setAsOf(e.target.value)
                              }}
                            />
                          )}
                        </Field>
                      )}
                      {(!link || cross) && objects.length > 1 && (
                        <Field label="同粒度对照（可选）">
                          {(id) => (
                            <BiSelect
                              id={id}
                              value={other}
                              onChange={(e) => {
                                clear()
                                setOther(e.target.value)
                                setSecond('')
                              }}
                            >
                              <option value="">不对照</option>
                              {options(
                                objects.filter(
                                  (o) =>
                                    o.ref.id !== source &&
                                    o.metrics.length > 0 &&
                                    (!link || alignedPaths(catalog.paths, link, o).length > 0),
                                ),
                              )}
                            </BiSelect>
                          )}
                        </Field>
                      )}
                      {peer && (
                        <Field label="对照指标" hint={peer.timeRole}>
                          {(id, h) => (
                            <BiSelect
                              id={id}
                              aria-describedby={h}
                              value={second}
                              onChange={(e) => {
                                reset()
                                setSecond(e.target.value)
                              }}
                            >
                              <option value="">请选择指标</option>
                              {peer.metrics.map((m) => (
                                <option value={m.key} key={m.key}>
                                  {m.name}
                                </option>
                              ))}
                            </BiSelect>
                          )}
                        </Field>
                      )}
                      {peer && link && (
                        <Field
                          label="对照事实的归属路径"
                          hint="两边必须指向同一历史对象版本与时间模式。"
                        >
                          {(id, h) => (
                            <BiSelect
                              id={id}
                              aria-describedby={h}
                              value={peerPath}
                              onChange={(e) => {
                                clear()
                                setPeerPath(e.target.value)
                              }}
                            >
                              <option value="">请选择同一目标的关系</option>
                              {peerRoutes.map((r) => (
                                <option key={r.ref.id} value={r.ref.id}>
                                  {r.label} · {TIME_MODES[r.mode]}
                                </option>
                              ))}
                            </BiSelect>
                          )}
                        </Field>
                      )}
                      {peer && pilots?.multiFact && (
                        <Field
                          label="对齐后计算"
                          hint="仅对同单位可加指标开放，按上方指标顺序计算。"
                        >
                          {(id, h) => (
                            <BiSelect
                              id={id}
                              aria-describedby={h}
                              value={calculation}
                              onChange={(e) => {
                                reset()
                                setCalculation(e.target.value as FactCalculation | '')
                              }}
                            >
                              <option value="">并列展示</option>
                              <option value="DIFFERENCE">查询指标 − 对照指标</option>
                              <option value="RATIO">查询指标 ÷ 对照指标</option>
                            </BiSelect>
                          )}
                        </Field>
                      )}
                      {(link ? pilots?.temporal : pilots?.multiFact) && (
                        <Field label="时间粒度">
                          {(id) => (
                            <BiSelect
                              id={id}
                              value={grain}
                              onChange={(e) => {
                                reset()
                                setGrain(e.target.value as FactGrain | '')
                              }}
                            >
                              <option value="">整个期间</option>
                              <option value="day">按日</option>
                              <option value="week">按周</option>
                              <option value="month">按月</option>
                              <option value="quarter">按季度</option>
                              <option value="year">按年</option>
                            </BiSelect>
                          )}
                        </Field>
                      )}
                      <Field label="分组维度">
                        {(id) => (
                          <BiSelect
                            id={id}
                            value={group}
                            onChange={(e) => {
                              reset()
                              setGroup(e.target.value)
                            }}
                          >
                            <option value="">
                              {link || (peer && !pilots?.multiFact)
                                ? '请选择共同或关联维度'
                                : '不分组'}
                            </option>
                            {choices.map((d) => (
                              <option key={d.key} value={d.key}>
                                {d.name}
                              </option>
                            ))}
                          </BiSelect>
                        )}
                      </Field>
                      <Field label="筛选维度">
                        {(id) => (
                          <BiSelect
                            id={id}
                            value={filter}
                            onChange={(e) => {
                              reset()
                              setFilter(e.target.value)
                            }}
                          >
                            <option value="">不筛选</option>
                            {dims.map((d) => (
                              <option key={d.key} value={d.key}>
                                {d.name}
                              </option>
                            ))}
                          </BiSelect>
                        )}
                      </Field>
                    </div>
                  </fieldset>
                  {filter && (
                    <div className="bi-inline-row">
                      <Button
                        size="sm"
                        variant="outline"
                        isDisabled={!ready || busy}
                        onPress={() => void send('values')}
                      >
                        查询可用取值
                      </Button>
                      {values && (
                        <BiSelect
                          aria-label="筛选取值"
                          value={value}
                          onChange={(e) => setValue(e.target.value)}
                        >
                          <option value="">{values.length ? '请选择取值' : '没有可用取值'}</option>
                          {values.map((v) => (
                            <option value={v.id} key={v.id}>
                              {v.label}
                            </option>
                          ))}
                        </BiSelect>
                      )}
                    </div>
                  )}
                </>
              )}
            </>
          )}
        </>
      )}
      {error && (
        <p role="alert" className="notice bad">
          {error}
        </p>
      )}
    </BiDialog>
  )
}
