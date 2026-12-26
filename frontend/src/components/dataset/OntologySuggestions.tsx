import { Button } from '@heroui/react'
import { useState } from 'react'
import { api } from '../../lib/api'
import { ADVICE_TYPES, type Advice, type Catalog, type Draft } from '../../lib/ontology'
import { Field } from '../Field'
import { BiDialog, BiSelect } from '../ui'

export function OntologySuggestions({
  catalog,
  onAdopt,
}: {
  catalog: Catalog
  onAdopt: (draft?: Draft | null) => void
}) {
  const [source, setSource] = useState('')
  const [list, setList] = useState<Advice[]>()
  const [selected, setSelected] = useState<Advice>()
  const [busy, setBusy] = useState(false)
  const [message, setMessage] = useState('')
  const [error, setError] = useState('')
  const draft = catalog.drafts.find((d) => 'draft:' + d.id === source)
  const id = draft?.id ?? source.slice(3)
  async function load() {
    setBusy(true)
    setError('')
    setMessage('')
    setList(undefined)
    try {
      setList(await api.ontology.advice(id, draft))
    } catch (e) {
      setError(e instanceof Error ? e.message : '无法读取建议')
    } finally {
      setBusy(false)
    }
  }
  async function adopt(item: Advice, form: HTMLFormElement) {
    if (busy) return
    const fields: Record<string, string> = {}
    new FormData(form).forEach((v, k) => {
      fields[k] = String(v)
    })
    setBusy(true)
    setError('')
    try {
      const result = await api.ontology.adopt(id, draft, item, fields)
      setMessage(
        result.draft
          ? '已保存业务定义草稿。'
          : item.kind === 'METRIC'
            ? '已生成指标草稿，请到指标中心试算并送审。'
            : '已生成词义提案，请到口径治理回放验证。',
      )
      setList(undefined)
      setSelected(undefined)
      onAdopt(result.draft)
    } catch (e) {
      setError(e instanceof Error ? e.message : '未能采用建议')
    } finally {
      setBusy(false)
    }
  }
  const field = (key: string, label: string, value = '', required = true) => (
    <Field label={label}>
      {(id) => <input id={id} name={key} required={required} defaultValue={value} />}
    </Field>
  )
  const problem = error && (
    <p role="alert" className="notice bad">
      {error}
    </p>
  )
  return (
    <details className="mb-5 border-y border-separator py-3 text-sm">
      <summary className="cursor-pointer font-medium">从元数据获取建模建议</summary>
      <p className="my-2 text-xs text-muted">
        先选择数据集识别对象，或选择已保存定义推荐属性、事件、关系、公式和业务词义。建议只进入草稿。
      </p>
      <div className="bi-inline-row">
        <BiSelect
          aria-label="建模建议来源"
          disabled={busy}
          value={source}
          onChange={(e) => {
            setSource(e.target.value)
            setList(undefined)
            setError('')
            setMessage('')
          }}
        >
          <option value="">选择建议来源</option>
          <optgroup label="从数据集识别对象">
            {catalog.datasets.map((d) => (
              <option value={'ds:' + d.key} key={d.key}>
                {d.name} · {d.key}
              </option>
            ))}
          </optgroup>
          <optgroup label="为定义补全建模">
            {catalog.drafts
              .filter(
                (d) =>
                  d.definition.kind !== 'RELATION' && !['SUBMITTED', 'APPROVED'].includes(d.state),
              )
              .map((d) => (
                <option key={d.id} value={'draft:' + d.id}>
                  {d.definition.label} · {d.definition.key}
                </option>
              ))}
          </optgroup>
        </BiSelect>
        <Button
          size="sm"
          variant="outline"
          isDisabled={!source || busy}
          onPress={() => void load()}
        >
          获取建议
        </Button>
      </div>
      {!selected && problem}
      {message && <p role="status">{message}</p>}
      {list && !list.length && (
        <p role="status">当前可见字段不足以生成可靠建议，请检查身份字段和指标绑定。</p>
      )}
      {list?.map((item) => (
        <div
          key={item.candidateId}
          className="flex flex-wrap items-center justify-between gap-2 border-t border-separator py-3"
        >
          <div className="min-w-0 flex-1 wrap-anywhere">
            <strong>
              {ADVICE_TYPES[item.kind]} · {item.label}
            </strong>
            <p className="mt-1 text-xs text-muted">{item.basis}</p>
          </div>
          <button
            type="button"
            className="bi-link-btn"
            onClick={() => {
              setSelected(item)
              setError('')
            }}
          >
            核对建议
          </button>
        </div>
      ))}
      {selected && (
        <BiDialog
          title="核对建模建议"
          subtitle={selected.label}
          onClose={() => {
            setSelected(undefined)
            setError('')
          }}
          footer={
            <Button size="sm" type="submit" form="adopt-suggestion" isDisabled={busy}>
              采用为草稿
            </Button>
          }
        >
          <form
            id="adopt-suggestion"
            className="flex flex-col gap-3"
            onSubmit={(e) => {
              e.preventDefault()
              void adopt(selected, e.currentTarget)
            }}
          >
            <dl className="props">
              <div>
                <dt>依据</dt>
                <dd>{selected.basis}</dd>
              </div>
              <div>
                <dt>需确认</dt>
                <dd>{selected.assumption}</dd>
              </div>
              <div>
                <dt>反例</dt>
                <dd>{selected.counterexample}</dd>
              </div>
              <div>
                <dt>后续核验</dt>
                <dd>{selected.verification}</dd>
              </div>
            </dl>
            {selected.kind === 'METRIC' && field('key', '新指标标识')}
            {['METRIC', 'PROPERTY', 'CONCEPT'].includes(selected.kind) &&
              field('label', '业务名称', selected.label)}
            {['METRIC', 'PROPERTY'].includes(selected.kind) &&
              field(
                'unit',
                '单位（度量必填）',
                '',
                selected.kind === 'METRIC' ||
                  catalog.datasets
                    .find((d) => d.key === draft?.definition.dataset)
                    ?.fields.find((f) => f.key === selected.key)?.semanticType === 'MEASURE',
              )}
            {selected.kind === 'CONCEPT' && (
              <>
                {field('phrase', '已授权的脱敏短语', selected.label)}
                {field('positive', '正例（包含该短语）')}
                {field('negative', '反例')}
              </>
            )}
            <label className="bi-choice">
              <input type="checkbox" required />
              我已核对上述假设，同意保存在草稿中
            </label>
            {problem}
          </form>
        </BiDialog>
      )}
    </details>
  )
}
