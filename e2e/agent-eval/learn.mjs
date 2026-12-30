// 失败工单先生成脱敏候选，不能把待评程序自己的结论直接当成正确答案。
import { readFileSync } from 'node:fs'
import { join } from 'node:path'
import { assert } from './score.mjs'
import { put, read, folder, objectHash, suite, hash } from './suite.mjs'
const [command, src, out] = process.argv.slice(2)
try {
  if (command === 'draft') {
    const r = read(src)
    assert(
      r.schema === 1 && /^[a-f0-9]{64}$/.test(r.intake) && typeof r.state === 'string',
      '需要原始诊断记录',
    )
    folder(out)
    put(join(out, 'request.json'), {
      id: null,
      input: {
        summary: null,
        layer: r.layers?.incident?.layer ?? null,
        version: r.layers?.incident?.version ?? null,
      },
      args: { target: r.baseline ?? null, incident: null, current: null },
    })
    put(join(out, 'review.json'), {
      intake: r.intake,
      source: objectHash(r),
      reviewer: null,
      expected: { state: null, profile: null, proof: [] },
      counterexample: null,
      instructions:
        '根据原始观测核实结论，补同一现象的反例。脱敏后单独建题，不复制模型输出当答案。',
    })
  } else if (command === 'extend' || command === 'retain') {
    // 只接受在新目录中准备好的增量，不能覆盖或删除历史条目。
    const prior = suite(src),
      next = {
        tasks: read(join(out, 'inbox/requests.json')),
        labels: read(join(out, 'labels.json')),
      }
    const q = read(join(src, 'lock.json'))
    const lookup = (rows) => new Map(rows.map((row) => [row.id, objectHash(row)]))
    const a = lookup(next.tasks),
      b = lookup(next.labels)
    if (command === 'extend')
      assert(next.tasks.length > prior.tasks.length, '至少加入一个经过复核的样本')
    for (const row of prior.tasks) assert(a.get(row.id) === objectHash(row), '不得覆盖已冻结工单')
    for (const row of prior.labels) assert(b.get(row.id) === objectHash(row), '不得更改旧标准')
    for (const [file, sha] of Object.entries(q.files))
      if (file !== 'requests.json')
        assert(hash(readFileSync(join(out, 'inbox', file))) === sha, '旧附件丢失或变化')
    console.log(suite(out, command === 'extend').digest)
  } else throw Error('仅支持 draft、extend 或 retain')
} catch (e) {
  console.error(e.message)
  process.exitCode = 2
}
