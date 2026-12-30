import { ReleaseDesk } from './ReleaseDesk'
import { OntologySuggestions } from './OntologySuggestions'
import { Button } from '@heroui/react'
import { Boxes, Plus } from 'lucide-react'
import { useEffect, useRef, useState } from 'react'
import { api } from '../../lib/api'
import {
  CARDINALITIES,
  KINDS,
  STATES,
  TIME_MODES,
  referenced,
  type Asset,
  type AssetRef,
  type Catalog,
  type Draft,
  type Transition,
} from '../../lib/ontology'
import { ConfirmDialog, BiDialog, BiSelect, EmptyState, PageHeader } from '../ui'
import { OntologyEditor } from './OntologyEditor'
import { OntologyEntityGraph } from './OntologyEntityGraph'

type Dialog = { edit: true; draft?: Draft } | { edit: false; draft: Draft }

export function OntologyCatalog({ user, onBack }: { user: string; onBack: () => void }) {
  const [catalog, setCatalog] = useState<Catalog | null>(null)
  const [kind, setKind] = useState('')
  const [status, setStatus] = useState('')
  const [query, setQuery] = useState('')
  const [reload, setReload] = useState(0)
  const [dialog, setDialog] = useState<Dialog | null>(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const pending = useRef(false)
  const trigger = useRef<HTMLElement | null>(null)

  useEffect(() => {
    let active = true
    api.ontology.catalog().then(
      (data) => {
        if (active) setCatalog(data)
      },
      (e: Error) => {
        if (active) setError(e.message)
      },
    )
    return () => {
      active = false
    }
  }, [reload])

  function open(next: Dialog) {
    trigger.current = document.activeElement instanceof HTMLElement ? document.activeElement : null
    setDialog(next)
  }
  function close() {
    setDialog(null)
    setError('')
    trigger.current?.focus()
  }
  async function run(send: () => Promise<Draft>) {
    if (pending.current) return
    pending.current = true
    setBusy(true)
    setError('')
    try {
      const updated = await send()
      setCatalog(
        (current) =>
          current && {
            ...current,
            drafts: [updated, ...current.drafts.filter((d) => d.id !== updated.id)],
            assets:
              updated.state === 'PUBLISHED'
                ? [updated.definition, ...current.assets.filter((a) => a.id !== updated.id)]
                : current.assets,
          },
      )
      setDialog((current) => current && { edit: false, draft: updated })
      // 发布改变语义目录版本，其他待审批修订可能需要重新校验。
      if (updated.state === 'PUBLISHED') setReload((n) => n + 1)
    } catch (e) {
      setError(e instanceof Error ? e.message : '操作失败，请重试。')
    } finally {
      pending.current = false
      setBusy(false)
    }
  }
  const term = query.trim().toLowerCase()
  const rows = catalog?.drafts.filter(
    ({ definition: a, state }) =>
      (!kind || a.kind === kind) &&
      (!status || state === status) &&
      (!term ||
        [a.label, a.key, a.domain, a.stewardRef].some((v) => v.toLowerCase().includes(term))),
  )
  return (
    <>
      <PageHeader
        title="业务对象"
        backLabel="数据集"
        onBack={onBack}
        subtitle="定义客户、订单等对象，以及发生的事件和彼此的关系。发布只更新语义目录，不扫描数据，也不执行关联。"
        actions={
          <>
            <Button
              size="sm"
              variant="outline"
              isDisabled={busy}
              onPress={() => {
                setError('')
                setCatalog(null)
                setReload((n) => n + 1)
              }}
            >
              刷新目录
            </Button>
            <Button
              size="sm"
              isDisabled={busy || !catalog?.datasets.length}
              onPress={() => open({ edit: true })}
            >
              <Plus className="size-4" aria-hidden="true" />
              新建定义
            </Button>
          </>
        }
      />
      {error && !dialog && (
        <p className="notice bad" role="alert">
          {error}
        </p>
      )}
      {!catalog && !error && <p role="status">正在加载业务对象…</p>}
      {catalog && rows && (
        <>
          <div className="mb-4 flex flex-wrap items-center gap-2">
            <input
              type="search"
              className="bi-input w-full sm:max-w-xs"
              aria-label="搜索业务定义"
              placeholder="按名称、标识、业务域或负责人搜索"
              value={query}
              onChange={(e) => setQuery(e.target.value)}
            />
            <BiSelect
              aria-label="筛选定义类型"
              value={kind}
              onChange={(e) => setKind(e.target.value)}
            >
              <option value="">全部类型</option>
              {Object.entries(KINDS).map(([v, label]) => (
                <option key={v} value={v}>
                  {label}
                </option>
              ))}
            </BiSelect>
            <BiSelect
              aria-label="筛选定义状态"
              value={status}
              onChange={(e) => setStatus(e.target.value)}
            >
              <option value="">全部状态</option>
              {Object.entries(STATES).map(([v, label]) => (
                <option key={v} value={v}>
                  {label}
                </option>
              ))}
            </BiSelect>
          </div>
          <OntologySuggestions
            catalog={catalog}
            onAdopt={(draft) => {
              setReload((i) => i + 1)
              if (draft) open({ edit: false, draft })
            }}
          />
          <ReleaseDesk catalog={catalog} refresh={() => setReload((n) => n + 1)} />
          {!rows.length ? (
            <EmptyState
              icon={<Boxes className="size-5" aria-hidden="true" />}
              title={catalog.drafts.length ? '没有匹配的定义' : '还没有业务定义'}
              description={
                catalog.drafts.length
                  ? '请换个关键词或筛选条件。'
                  : catalog.datasets.length
                    ? '先创建一个对象，再为已发布的对象定义事件或关系。'
                    : '请先发布数据集，再创建业务对象。'
              }
            />
          ) : (
            <div className="bi-table-wrap">
              <table className="bi-table" aria-label="业务定义">
                <thead>
                  <tr>
                    {['名称', '类型', '业务域', '负责人', '最新修订', '已发布版本'].map((h) => (
                      <th scope="col" key={h}>
                        {h}
                      </th>
                    ))}
                  </tr>
                </thead>
                <tbody>
                  {rows.map((d) => {
                    const a = d.definition
                    const released = catalog.assets.find((x) => x.id === d.id)
                    return (
                      <tr key={d.id}>
                        <td>
                          <button
                            className="bi-link-btn"
                            type="button"
                            disabled={busy}
                            onClick={() => open({ edit: false, draft: d })}
                          >
                            {a.label}
                          </button>
                          <div className="mono text-xs text-muted">{a.key}</div>
                        </td>
                        <td>{KINDS[a.kind]}</td>
                        <td>{a.domain}</td>
                        <td>{a.stewardRef}</td>
                        <td>
                          <span className="bi-num">v{a.revision}</span> · {STATES[d.state]}
                        </td>
                        <td className="bi-num">{released ? 'v' + released.revision : '—'}</td>
                      </tr>
                    )
                  })}
                </tbody>
              </table>
            </div>
          )}
          {dialog?.edit && (
            <OntologyEditor
              key={dialog.draft?.id ?? 'new'}
              catalog={catalog}
              user={user}
              previous={dialog.draft}
              error={error}
              busy={busy}
              close={close}
              save={(a) => run(() => api.ontology.save(a, dialog.draft))}
            />
          )}
          {dialog && !dialog.edit && (
            <DefinitionDetail
              key={dialog.draft.id + dialog.draft.state}
              catalog={catalog}
              draft={dialog.draft}
              error={error}
              busy={busy}
              close={close}
              edit={() => {
                setError('')
                setDialog({ edit: true, draft: dialog.draft })
              }}
              transition={(action) => run(() => api.ontology.transition(dialog.draft, action))}
            />
          )}
        </>
      )}
    </>
  )
}

function DefinitionDetail({
  catalog,
  draft,
  busy,
  error,
  close,
  edit,
  transition,
}: {
  catalog: Catalog
  draft: Draft
  busy: boolean
  error: string
  close: () => void
  edit: () => void
  transition: (action: Transition) => void
}) {
  const [confirm, setConfirm] = useState(false)
  const { state, definition } = draft
  const previous = catalog.assets.find(
    (a) => a.id === draft.id && a.revision !== definition.revision,
  )
  const editable = state !== 'SUBMITTED' && state !== 'APPROVED'
  return (
    <BiDialog
      title="定义详情"
      busy={busy}
      wide
      onClose={close}
      subtitle={`${KINDS[definition.kind]} · v${definition.revision} · ${STATES[state]} · 创建人 ${draft.author}`}
      footer={
        <div className="flex flex-wrap justify-end gap-2">
          {editable && (
            <Button size="sm" variant="outline" isDisabled={busy} onPress={edit}>
              {state === 'PUBLISHED' ? '创建新修订' : '编辑草稿'}
            </Button>
          )}
          {state === 'DRAFT' && (
            <Button size="sm" isDisabled={busy} onPress={() => transition('validate')}>
              校验定义
            </Button>
          )}
          {state === 'REVIEWABLE' && (
            <Button size="sm" isDisabled={busy} onPress={() => transition('submit')}>
              提交审批
            </Button>
          )}
          {state === 'SUBMITTED' && draft.canReview && (
            <>
              <Button
                size="sm"
                variant="outline"
                isDisabled={busy}
                onPress={() => transition('reject')}
              >
                退回修改
              </Button>
              <Button size="sm" isDisabled={busy} onPress={() => transition('approve')}>
                通过审批
              </Button>
            </>
          )}
          {state === 'APPROVED' && (
            <Button
              size="sm"
              aria-haspopup="dialog"
              isDisabled={busy}
              onPress={() => setConfirm(true)}
            >
              发布定义
            </Button>
          )}
        </div>
      }
    >
      {state === 'APPROVED' && confirm && (
        <ConfirmDialog
          title="发布定义"
          name={`${definition.label} · v${definition.revision}`}
          description="本次修订将发布到语义目录，不会执行数据关联。"
          action="确认发布"
          busy={busy}
          onClose={() => setConfirm(false)}
          onConfirm={() => transition('publish')}
        >
          {error && (
            <p role="alert" className="text-danger">
              {error}
            </p>
          )}
        </ConfirmDialog>
      )}
      <Definition asset={definition} catalog={catalog} />
      {(definition.kind === 'OBJECT' || definition.kind === 'EVENT') && (
        <OntologyEntityGraph asset={definition} catalog={catalog} />
      )}
      {previous && (
        <details className="mt-5 border-t border-separator pt-4 text-sm">
          <summary className="cursor-pointer font-medium">
            对照已发布版本 v{previous.revision}
          </summary>
          <Definition asset={previous} catalog={catalog} />
        </details>
      )}
      <p role="status" className="mt-4 text-sm text-muted">
        {state === 'SUBMITTED' && !draft.canReview && '请另一位有审批权限的管理员核对定义。'}
        {state === 'REJECTED' && '请编辑草稿并重新校验。'}
        {state === 'DRAFT' && '校验只核对定义和引用，不验证实际数据是否唯一。'}
        {busy && ' 正在处理…'}
      </p>
      {error && (
        <p className="notice bad" role="alert">
          {error}
        </p>
      )}
    </BiDialog>
  )
}

function Definition({ asset: a, catalog }: { asset: Asset; catalog: Catalog }) {
  const ds = catalog.datasets.find((d) => d.key === a.dataset)
  const r = a.relation
  const time = r?.timeBinding
  const name = (ref: AssetRef) => {
    const asset = referenced(catalog.assets, ref)
    return asset
      ? `${asset.label} · ${asset.key} v${ref.revision}`
      : `引用版本 v${ref.revision} 不可用`
  }
  const rows = [
    ['标识', a.key],
    ['业务域', a.domain],
    ['负责人', a.stewardRef],
    ['数据集', ds ? ds.name + ' · ' + ds.key : a.dataset],
    ['粒度', a.grain],
    ['编码体系', a.profile?.namespace],
    [
      '业务时间',
      a.profile &&
        [
          a.profile.timeRole,
          a.profile.zone,
          a.profile.calendar === 'fiscal' ? '财务日历' : '自然日历',
        ].join(' · '),
    ],
    ['币种', a.profile?.currency],
    ['状态属性', a.profile?.stateProperty],
    ['允许的状态', a.profile?.allowedCodes.join('、')],
    ['终态', a.profile?.terminalCodes.join('、')],
    ['允许的迁移', a.profile?.transitions.join('，')],
    ['身份字段', a.identityFields.join(' + ')],
    ['发生时间', a.occurredAt],
    ['主体对象', a.subjects.map(name).join('、')],
    ['指标', a.metricRefs.join('、')],
    ['来源', r && name(r.source)],
    ['目标', r && name(r.target)],
    ['关联键', r?.keyPairs.map((p) => p.from + ' → ' + p.to).join('，')],
    ['关系类型', r && CARDINALITIES[r.cardinality] + (r.optional ? '，允许无匹配' : '，必须匹配')],
    ['时间归属', time && TIME_MODES[time.mode]],
    ['事实时间', time?.factTime],
    ['有效期起点', time?.validFrom],
    ['有效期终点', time?.validTo],
    ['时区', time?.zone],
    ['时间精度', time?.precision],
  ]
  return (
    <section className="mt-3 text-sm wrap-anywhere">
      <h4 className="mb-3 font-semibold">{a.label}</h4>
      <dl className="bi-form-grid-2">
        {rows.map(([label, value]) =>
          value ? (
            <div key={label}>
              <dt className="text-xs text-muted">{label}</dt>
              <dd>{value}</dd>
            </div>
          ) : null,
        )}
      </dl>
      {a.properties.length > 0 && (
        <>
          <h4 className="mt-4 font-semibold">属性</h4>
          <ul>
            {a.properties.map((p) => (
              <li key={p.id}>
                {p.role}（{p.id}） · {p.field} {p.unit && ' · ' + p.unit}
              </li>
            ))}
          </ul>
        </>
      )}
    </section>
  )
}
