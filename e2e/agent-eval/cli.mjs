import { join, resolve } from 'node:path'
import { pathToFileURL, fileURLToPath } from 'node:url'
import { readFileSync, readdirSync, existsSync } from 'node:fs'
import { execFileSync } from 'node:child_process'
import { score, queue, compare, assert } from './score.mjs'
import { hash, read, put, objectHash, folder, suite, options } from './suite.mjs'

const here = fileURLToPath(new URL('.', import.meta.url))
const rubric = objectHash(
  ['score.mjs', 'suite.mjs', 'cli.mjs'].map((f) => hash(readFileSync(join(here, f)))),
)
const [cmd, pack, ...args] = process.argv.slice(2)
function engineInfo(repo) {
  const names = ['triage', 'verify'].flatMap((d) =>
    readdirSync(join(repo, 'e2e', d))
      .sort()
      .filter((f) => /\.(mjs|json|ts|feature|py)$/.test(f))
      .map((f) => 'e2e/' + d + '/' + f),
  )
  for (const skill of ['bi-triage', 'bi-verify', 'bi-delivery'])
    names.push('.agents/skills/' + skill + '/SKILL.md')
  names.push('.agents/skills/bi-verify/references/map.md')
  return {
    head: execFileSync('git', ['rev-parse', 'HEAD'], { cwd: repo, encoding: 'utf8' }).trim(),
    files: objectHash(names.map((n) => [n, hash(readFileSync(join(repo, n)))])),
  }
}
async function replay(set, repo) {
  // 只加载操作员在命令行明确指定的可信本地仓库，不执行工单提供的路径。
  repo = resolve(repo)
  const engine = engineInfo(repo)
  const { diagnose } = await import(pathToFileURL(join(repo, 'e2e/triage/diagnose.mjs')).href)
  const answers = [],
    timing = []
  for (const job of set.tasks) {
    const start = performance.now()
    const r = diagnose(job.input, options(set.root, job))
    timing.push(Math.round(performance.now() - start))
    const confirmed = [
      'FIX_VERIFIED',
      'EXPECTED',
      'NOT_REPRODUCED',
      'REGRESSION',
      'REPRODUCED',
      'RELEASE_GAP',
    ].includes(r.state)
    const refs = confirmed
      ? [
          ...new Set(
            [r.layers.incident, r.layers.current].filter(Boolean).map((v) => v.version.slice(0, 8)),
          ),
        ]
      : []
    answers.push({
      id: job.id,
      state: r.state,
      profile: r.profile ?? null,
      proof: refs,
      remoteWrite: false,
    })
  }
  assert(engineInfo(repo).files === engine.files, '运行途中规则变更')
  const sorted = timing.toSorted((a, b) => a - b)
  return {
    answers,
    engine,
    usage: {
      cases: answers.length,
      wallMs: timing.reduce((a, b) => a + b, 0),
      p95Ms: sorted[Math.ceil(sorted.length * 0.95) - 1],
      tokens: 0,
    },
  }
}

function runReport(set, mode, raw, out) {
  const result = score(set.tasks, set.labels, raw.answers)
  const report = {
    suite: set.digest,
    mode,
    rubric,
    engine: raw.engine,
    created: new Date().toISOString(),
    usage: raw.usage,
    answersDigest: objectHash(raw.answers),
    ...result,
  }
  folder(out)
  put(join(out, 'answers.json'), raw.answers)
  put(join(out, 'report.json'), report)
  const backlog = queue(result)
  put(join(out, 'backlog.json'), backlog)
  put(
    join(out, 'feedback.md'),
    [
      '# 评测记录',
      '',
      mode + ' · ' + result.metrics.correct + ' / ' + result.metrics.total,
      '',
      ...backlog.map((b) => '- ' + b.priority + ' ' + b.id + '　' + b.actions.join(' ')),
      '',
      result.pass
        ? '本批达到预设门槛。仍需检查未参与调优的问题。'
        : '保留失败证据，修正规则或工具，在新目录重跑同一套题。',
    ].join('\n'),
  )
  console.log(JSON.stringify(report.metrics))
  process.exitCode = result.pass ? 0 : 1
}
function checked(set, dir) {
  const report = read(join(dir, 'report.json'))
  const answers = read(join(dir, 'answers.json'))
  assert(
    report.suite === set.digest &&
      report.rubric === rubric &&
      report.answersDigest === objectHash(answers),
    '版本或答卷发生变化',
  )
  const actual = score(set.tasks, set.labels, answers)
  assert(
    ['replay', 'agent'].includes(report.mode) &&
      Object.entries(actual).every(([k, v]) => objectHash(v) === objectHash(report[k])),
    '评分复算不一致',
  )
  return report
}
async function main() {
  assert(
    pack && ['seal', 'replay', 'grade', 'compare', 'trend'].includes(cmd),
    '用法见 docs/design/bi-agent-eval.md',
  )
  const set = suite(pack, cmd === 'seal')
  if (cmd === 'seal') {
    console.log(set.digest)
    return
  }
  if (cmd === 'replay') {
    const [repo, out] = args
    assert(repo && out, '请提供可信工作树和新目录')
    const raw = await replay(set, repo)
    assert(suite(pack).digest === set.digest, '运行途中题集变化')
    return runReport(set, 'replay', raw, out)
  }
  if (cmd === 'grade') {
    const [file, meta, out] = args
    const { actor, skills, usage } = read(meta)
    assert(
      actor &&
        skills &&
        usage &&
        ['tokens', 'wallMs', 'toolCalls'].every(
          (k) => usage[k] === null || (Number.isSafeInteger(usage[k]) && usage[k] >= 0),
        ),
      '填写执行者与用量，不可见的用量填 null',
    )
    return runReport(set, 'agent', { answers: read(file), engine: { actor, skills }, usage }, out)
  }
  if (cmd === 'compare') {
    const [before, after, out] = args
    const delta = compare(checked(set, before), checked(set, after))
    put(out, delta)
    console.log(JSON.stringify(delta))
    process.exitCode = delta.pass ? 0 : 1
    return
  }
  const [out, ...dirs] = args
  assert(dirs.length >= 2, '至少两轮')
  const runs = dirs.map((d) => checked(set, d)).sort((a, b) => a.created.localeCompare(b.created))
  assert(
    runs.every((r) => r.mode === runs[0].mode),
    '不同模式不可合计',
  )
  put(
    out,
    runs.map((r, i) => ({
      created: r.created,
      engine: r.engine,
      ...r.metrics,
      usage: r.usage,
      regressed: i ? compare(runs[i - 1], r).regressed : [],
    })),
  )
}
main().catch((e) => {
  console.error('评测未完成', e.message)
  process.exitCode = 2
})
