#!/usr/bin/env node
/**
 * 每周巡检主线。只读 Git 历史和 GitHub 记录，输出报告，不改代码、不发评论。
 *
 *   node scripts/patrol.mjs [--days 7] [--until 2027-01-01T00:00:00+08:00] [--weeks 4]
 *                           [--out 报告文件] [--record docs/design/delivery-metrics.md]
 *
 * 退出码：0 报告完整，1 命令出错，2 有一部分没取到，报告中已注明。
 */
import { execFile, execFileSync } from 'node:child_process'
import { createHash } from 'node:crypto'
import { existsSync, readFileSync, realpathSync, writeFileSync } from 'node:fs'
import { pathToFileURL } from 'node:url'
import { parseArgs, promisify } from 'node:util'
import { RULES, count } from './no-new-violations.mjs'
import { isProduct } from './pr-size.mjs'

const DAY = 86_400_000
/** 少于 3 行的重叠多是顺带改到，不算返工。调整后历史数据不可比，须重新生成记录。 */
const REWORK_LINES = 3
const MAX_LINES = Number(readFileSync(new URL('../config/checkstyle/checkstyle.xml', import.meta.url), 'utf8').match(/"FileLength"><property name="max" value="(\d+)"/)[1])
const NEAR = Math.ceil(MAX_LINES * 0.95)
const JAVA = 'backend/*/src/main/**/*.java'
const FIX = /^(?:fix\b|修复|修正|补上|阻止)/i
const REVIEWER = /^chatgpt-codex-connector/

/**
 * 审查意见和修复提交共用的分类，取第一个命中的。code 为真时只看后端代码：
 * 脚本和页面里的「保留」多指文件或状态，与查询语义无关。
 */
export const CATEGORIES = [
  {
    id: '部分数据当作全部',
    hint: '合计、对比和结论须读取全部行，见计算口径红线',
    pattern: /全部(?:行|取值)|前 ?\d+ 行|预览行|行数上限|截断|every (?:value|row)|all rows|(?:full|incomplete|partial) result|truncate|truncation|preview rows/i,
  },
  {
    id: '权限与租户',
    hint: '对照租户与权限红线，补越权和隔离测试',
    pattern: /tenant|permission|authoriz|redact|\bmasks?\b|visib|leak|session$|权限|租户|脱敏|越权|外发/i,
  },
  {
    id: '转换时丢失语义',
    hint: '已有查询用 edit() 修改，无法表达的条件须拒绝或追问',
    code: true,
    pattern: /preserve|preserving|retain|\bkeep\b|\bcarry\b|\bdrop(?:ping|ped)?\b|omit|silently|inherit|\b(?:apply|include|reject|match|honor|merge|intersect)\b|遗漏|丢失|漏掉|忽略|保留|不再把|被改掉|猜测|改动条件|反转/i,
  },
  {
    id: '并发与生命周期',
    hint: '补并发、重启和过期响应的用例',
    pattern: /\brac(?:e|ing)\b|concurren|\block|stale|shutdown|transaction|idempot|dedup|restart|watchdog|cache|重复提交|过期|并发|断线|卡住|残留|停止服务|竞态/i,
  },
  { id: '可空值', hint: '先取局部变量再判空', pattern: /\bnull|nullable|SpotBugs|空值|判空|可空|空指针/i },
  {
    id: '时间范围',
    hint: '核对起止日期、周期单位和时区',
    pattern: /\btime|\bdate|period|calendar|timezone|midnight|时间|日期|周期|时区|对比期/i,
  },
  {
    id: '交付工具',
    hint: '在脚本测试中补对应的失败路径',
    test: path => /^(?:scripts|\.github|\.githooks|e2e)\//.test(path),
    pattern: /^(?:fix|perf|ci)\((?:ci|eval)\)/i,
  },
]

/** 分类依据只有标题和所在文件，不读取正文，报告中也不复制正文。 */
export function classify(title, paths = []) {
  const backend = !paths.length || paths.some(path => path.startsWith('backend/'))
  return CATEGORIES.find(c => (c.pattern.test(title) && (!c.code || backend)) || (c.test && paths.length && paths.every(c.test)))?.id ?? '未归类'
}

export const title = body => body.split('\n')[0].replace(/!\[([^\]]*)\]\([^)]*\)|<[^>]+>|\*/g, '$1').replace(/P\d Badge/, '').trim()

/** -U0 差异中被修改或删除的旧行。空行、括号、注释和导入不代表行为变化。 */
export function changedLines(diff) {
  const files = []
  let old = 0, remaining = 0
  for (const line of diff.split('\n')) {
    if (remaining > 0) {
      if (line.startsWith('-')) {
        if (/[\p{L}\p{N}]/u.test(line) && !/^-\s*(?:import |package |\/\/|\/?\*)/.test(line)) files.at(-1).lines.push(old)
        old += 1
        remaining -= 1
        continue
      }
      if (line.startsWith(' ')) {
        old += 1
        remaining -= 1
        continue
      }
      if (line.startsWith('+') || line.startsWith('\\')) continue
      remaining = 0
    }
    if (line.startsWith('--- ')) files.push({ path: line === '--- /dev/null' ? null : line.slice(6), lines: [] })
    else if (line.startsWith('@@')) {
      const match = line.match(/^@@ -(\d+)(?:,(\d+))?/)
      old = Number(match[1])
      remaining = match[2] === undefined ? 1 : Number(match[2])
    }
  }
  return files.filter(file => file.path && isProduct(file.path) && file.lines.length)
}

/** 名称和内容都相同的私有方法。text 为 git grep -n 的输出，兼作行数统计。 */
export function scan(text) {
  const files = new Map()
  for (const line of text.split('\n')) {
    const match = line.match(/^[^:]+:([^:]+):\d+:(.*)$/s)
    if (match) files.set(match[1], [...(files.get(match[1]) ?? []), match[2]])
  }
  return digestFiles(files)
}

function digestFiles(files) {
  const bodies = new Map(), lengths = new Map()
  for (const [path, lines] of files) {
    lengths.set(path, lines.length)
    for (let i = 0; i < lines.length; i += 1) {
      const head = lines[i].match(/^( +)private (?!.*[=;]\s*$)[^=(]*?(\w+)\(/)
      if (!head) continue
      const end = lines.indexOf(head[1] + '}', i)
      // 两行以内的转发方法各写一份也合理。
      if (end < i + 3) continue
      const body = lines.slice(i, end).join('').replaceAll(/\s+/g, '')
      const key = head[2] + ' ' + createHash('sha256').update(body).digest('hex').slice(0, 12)
      bodies.set(key, new Set([...(bodies.get(key) ?? []), path]))
    }
  }
  return { lengths, copies: new Map([...bodies].filter(([, paths]) => paths.size > 1)) }
}

/** 周一零点（东八区）为界，返回 until 所在周及之前各周，由早到晚。 */
export function weeks(until, n) {
  const shift = 8 * 3_600_000
  const day = Math.floor((until + shift) / DAY)
  const monday = (day - ((day + 3) % 7)) * DAY - shift
  return Array.from({ length: n }, (_, i) => monday - (n - 1 - i) * 7 * DAY).map(from => ({ from, to: from + 7 * DAY }))
}

const git = (...args) => execFileSync('git', args, { encoding: 'utf8', maxBuffer: 256 * 1024 * 1024, stdio: ['ignore', 'pipe', 'pipe'] })
const run = promisify(execFile)
const gitAsync = async (...args) => (await run('git', args, { maxBuffer: 256 * 1024 * 1024 })).stdout
const gh = (...args) => execFileSync('gh', ['api', ...args], { encoding: 'utf8', maxBuffer: 256 * 1024 * 1024, stdio: ['ignore', 'pipe', 'pipe'] })
const at = (ref, time) => git('rev-list', '-1', '--first-parent', '--before=' + new Date(time).toISOString(), ref).trim()
const local = time => new Date(time + 8 * 3_600_000).toISOString().slice(0, 10)
const grep = commit => git('grep', '-n', '', commit, '--', JAVA)

/** 一次合并对应主线上的一个提交。未压缩的合并，把分支内的提交都算到这次合并。 */
function merges(ref, since, until) {
  const rows = git('log', '--first-parent', '--format=%H%x00%P%x00%cI%x00%s%x00%b%x01', '--since=' + new Date(since).toISOString(),
    '--until=' + new Date(until).toISOString(), ref).split('\x01').map(row => row.trim().split('\0')).filter(row => row.length > 3)
  const owner = new Map()
  const units = rows.map(([sha, parents, date, subject, body = '']) => {
    const merged = parents.includes(' ')
    const name = merged && subject.startsWith('Merge pull request') ? body.trim().split('\n')[0] || subject : subject
    const pr = subject.match(/#(\d+)/g)?.at(-1).slice(1)
    const unit = { sha, time: Date.parse(date), title: name.replace(/ \(#\d+\)$/, ''), pr: pr && Number(pr), fixedBy: [] }
    owner.set(sha, unit)
    if (merged) for (const inner of git('rev-list', '--no-merges', sha + '^1..' + sha).split('\n').filter(Boolean)) owner.set(inner, unit)
    return unit
  })
  return { units, owner }
}

/** 找出修复提交改掉的是谁最近写的代码。只新增代码的修复无法追溯，结果是下限。 */
async function trace({ owner }) {
  const fixes = []
  const shas = [...owner.keys()]
  if (!shas.length) return fixes
  const subjects = new Map(git('log', '--no-walk=unsorted', '--no-merges', '--format=%H%x00%s', ...shas).split('\n').filter(Boolean).map(l => l.split('\0')))
  // 整库格式化不是这些代码的来源，追溯时跳过。
  const style = [...subjects].filter(([, subject]) => /^style\b/.test(subject)).flatMap(([sha]) => ['--ignore-rev', sha])
  const queue = [...subjects].filter(([, subject]) => FIX.test(subject))
  async function one([sha, subject]) {
    const unit = owner.get(sha)
    const files = (await gitAsync('diff-tree', '-r', '--name-only', '--no-commit-id', sha)).split('\n').filter(Boolean)
    fixes.push({ sha, unit, title: subject, paths: files })
    const changed = changedLines(await gitAsync('-c', 'core.quotePath=off', 'diff-tree', '-p', '-U0', '-M', '-w', '--no-commit-id', sha))
    const hits = new Map()
    for (const { path, lines } of changed) {
      const spans = lines.reduce((out, n) => {
        if (out.at(-1)?.[1] === n - 1) out.at(-1)[1] = n
        else out.push([n, n])
        return out
      }, []).flatMap(([a, b]) => ['-L', a + ',' + b])
      const since = new Date(unit.time - 7 * DAY).toISOString()
      const text = await gitAsync('blame', '-l', '-s', '-w', '--since=' + since, ...style, ...spans, sha + '^', '--', path)
      for (const line of text.split('\n')) {
        const from = owner.get(line.slice(0, 40))
        if (from && from !== unit && unit.time - from.time <= 7 * DAY && unit.time >= from.time) hits.set(from, (hits.get(from) ?? 0) + 1)
      }
    }
    for (const [from, lines] of hits) if (lines >= REWORK_LINES) from.fixedBy.push({ unit, lines })
  }
  await Promise.all(Array.from({ length: 8 }, async () => { while (queue.length) await one(queue.shift()) }))
  return fixes.sort((a, b) => b.unit.time - a.unit.time)
}

/** 核对已合并 PR 的完整审查历史，不受统计窗口起始时间截断。 */
export function collectReviewed(nodes, fetchPrComments = () => []) {
  const reviewed = new Set()
  const noted = new Set()
  for (const pr of nodes) {
    const passed = pr.commits?.nodes?.[0]?.commit?.status?.contexts?.some(
      c => c.context === 'bi-codex-review' && c.state === 'SUCCESS',
    )
    if (!passed) continue
    reviewed.add(pr.number)
    const threads = pr.reviewThreads?.nodes ?? []
    let found = threads.some(t => REVIEWER.test(t.comments?.nodes?.[0]?.author?.login ?? ''))
    if (!found && pr.reviewThreads?.pageInfo?.hasNextPage) {
      found = fetchPrComments(pr.number).some(login => REVIEWER.test(login))
    }
    if (found) noted.add(pr.number)
  }
  return { reviewed, noted }
}

function remote(slug, since) {
  const comments = gh(`repos/${slug}/pulls/comments?since=${new Date(since).toISOString()}&sort=created&direction=asc&per_page=100`, '--paginate',
    '--jq', '.[] | select(.in_reply_to_id == null) | {user: .user.login, at: .created_at, pr: (.pull_request_url | split("/") | last | tonumber), path, body: (.body | split("\\n")[0])} | tojson')
    .split('\n').filter(Boolean).map(line => JSON.parse(line)).filter(c => REVIEWER.test(c.user))
    .map(c => ({ pr: c.pr, time: Date.parse(c.at), title: title(c.body), paths: [c.path] }))
  const [owner, name] = slug.split('/')
  const nodes = []
  let cursor = ''
  for (;;) {
    const page = JSON.parse(gh('graphql', '-f', 'owner=' + owner, '-f', 'name=' + name, ...(cursor ? ['-f', 'cursor=' + cursor] : []), '-f',
      'query=query($owner:String!,$name:String!,$cursor:String){repository(owner:$owner,name:$name){pullRequests(states:MERGED,first:100,after:$cursor,orderBy:{field:UPDATED_AT,direction:DESC}){pageInfo{hasNextPage endCursor}nodes{number updatedAt commits(last:1){nodes{commit{status{contexts{context state}}}}}reviewThreads(first:100){pageInfo{hasNextPage}nodes{comments(first:1){nodes{author{login}}}}}}}}}'))
      .data.repository.pullRequests
    nodes.push(...page.nodes)
    // 合并会刷新 updatedAt；按更新时间倒序扫到窗口起点即可覆盖期内全部合并 PR。
    if (!page.pageInfo.hasNextPage || !page.nodes.length || Date.parse(page.nodes.at(-1).updatedAt) < since) break
    cursor = page.pageInfo.endCursor
  }
  const fetchPrComments = number => gh(`repos/${slug}/pulls/${number}/comments?per_page=100`, '--paginate',
    '--jq', '.[] | select(.in_reply_to_id == null) | .user.login').split('\n').filter(Boolean)
  const { reviewed, noted } = collectReviewed(nodes, fetchPrComments)
  return { comments, reviewed, noted }
}

function nightly(slug, since, until) {
  const range = new Date(since).toISOString() + '..' + new Date(until).toISOString()
  const rows = gh(`repos/${slug}/actions/runs?event=schedule&created=${range}&per_page=100`, '--paginate',
    '--jq', '.workflow_runs[] | {id, name, conclusion, at: .created_at, url: .html_url} | tojson').split('\n').filter(Boolean).map(line => JSON.parse(line))
  const failed = rows.filter(r => r.conclusion && !['success', 'skipped'].includes(r.conclusion))
  for (const r of failed) r.jobs = gh(`repos/${slug}/actions/runs/${r.id}/jobs`, '--jq', '[.jobs[] | select(.conclusion == "failure") | .name] | join("、")').trim()
  return { total: rows.length, failed }
}

const percent = (part, whole) => whole ? Math.round((part / whole) * 100) + '%' : '无数据'
const label = unit => (unit.pr ? '#' + unit.pr : unit.sha.slice(0, 8)) + ' ' + unit.title.slice(0, 60)
const list = (items, max = 15) => items.length ? [...items.slice(0, max).map(i => '- ' + i), ...(items.length > max ? ['- 另有 ' + (items.length - max) + ' 项'] : [])] : ['- 无']

/** 按分类合并审查意见和修复提交。出现两次以上的单独列出，没归类的也列出，便于发现新问题。 */
export function group(comments, fixes) {
  const groups = new Map()
  const add = (kind, item) => {
    const id = classify(item.title, item.paths)
    if (!groups.has(id)) groups.set(id, { id, comments: [], fixes: [] })
    groups.get(id)[kind].push(item)
  }
  comments.forEach(c => add('comments', c))
  fixes.forEach(f => add('fixes', f))
  return [...groups.values()].sort((a, b) => (a.id === '未归类') - (b.id === '未归类') || b.comments.length + b.fixes.length - a.comments.length - a.fixes.length)
}

/** 已有行按周更新：返工率要过七天才能定，重跑时补上前几周的最终值。 */
export function record(text, rows) {
  const lines = text.split('\n')
  for (const row of rows) {
    const key = row.split('|')[1]
    const index = lines.findIndex(line => line.split('|')[1] === key)
    if (index >= 0) lines[index] = row
    else lines.splice(lines.findLastIndex(line => line.startsWith('|')) + 1, 0, row)
  }
  return lines.join('\n')
}

async function main() {
  const { values: o } = parseArgs({ options: { days: { type: 'string', default: '7' }, weeks: { type: 'string', default: '4' }, until: { type: 'string' },
    ref: { type: 'string', default: 'origin/main' }, out: { type: 'string' }, record: { type: 'string' } } })
  const until = o.until ? Date.parse(o.until) : Date.now()
  const days = Number(o.days), n = Number(o.weeks)
  if (!Number.isFinite(until) || !(days >= 1 && days <= 90) || !(n >= 1 && n <= 26)) throw new Error('用法：node scripts/patrol.mjs [--days 1-90] [--weeks 1-26] [--until 时间] [--out 文件] [--record 文件]')
  if (git('rev-parse', '--is-shallow-repository').trim() === 'true') throw new Error('需要完整历史，先执行 git fetch --unshallow')
  const since = until - days * DAY
  const periods = weeks(until, n)
  const first = Math.min(since, periods[0].from)
  const missing = []
  const attempt = (name, fallback, fetch) => {
    try { return fetch() } catch (error) {
      missing.push(name + '（' + String(error.stderr || error.message).trim().split('\n')[0].slice(0, 120) + '）')
      return fallback
    }
  }
  const slug = process.env.GITHUB_REPOSITORY || attempt('仓库名称', null, () => execFileSync('gh', ['repo', 'view', '--json', 'nameWithOwner', '--jq', '.nameWithOwner'], { encoding: 'utf8' }).trim())
  const online = attempt('审查意见', null, () => remote(slug, first))
  const nights = attempt('夜间任务', null, () => nightly(slug, since, until))
  const history = merges(o.ref, first - 7 * DAY, until)
  const fixes = await trace(history)
  const within = (from, to) => item => (item.time ?? item.unit.time) >= from && (item.time ?? item.unit.time) < to

  const head = at(o.ref, until), base = at(o.ref, since)
  if (!head || !base) throw new Error('主线历史不足 ' + days + ' 天')
  const now = scan(grep(head)), before = scan(grep(base))
  const assertions = commit => {
    try { return Object.values(JSON.parse(git('show', commit + ':frontend/eslint-suppressions.json'))).flatMap(Object.values).reduce((sum, rule) => sum + rule.count, 0) } catch { return null }
  }
  const counts = [...RULES.map(rule => [rule.id, count(base, rule), count(head, rule)]), ['前端类型断言登记', assertions(base), assertions(head)]]
  const near = [...now.lengths].filter(([path, size]) => size >= NEAR && (before.lengths.get(path) ?? 0) < NEAR).sort((a, b) => b[1] - a[1])
  const copies = [...now.copies].filter(([key, paths]) => paths.size > (before.copies.get(key)?.size ?? 1)).sort((a, b) => b[1].size - a[1].size)
  const groups = group((online?.comments ?? []).filter(within(since, until)), fixes.filter(within(since, until)))
  const reworked = history.units.filter(within(since, until)).filter(unit => unit.fixedBy.length)

  const rows = periods.filter(({ from, to }) => history.units.some(within(from, to))).map(({ from, to }) => {
    const units = history.units.filter(within(from, to))
    const again = units.filter(unit => unit.fixedBy.length)
    const comments = (online?.comments ?? []).filter(within(from, to))
    const lost = comments.filter(c => classify(c.title, c.paths) === '转换时丢失语义')
    const noted = online?.noted ?? new Set()
    const reviewed = units.filter(unit => online?.reviewed.has(unit.pr))
    const end = at(o.ref, Math.min(to, until))
    const size = end ? [...scan(grep(end)).lengths.values()].filter(lines => lines >= NEAR).length : '无数据'
    const query = end ? count(end, RULES.find(rule => rule.id === 'java-new-query')) : '无数据'
    const clean = reviewed.filter(unit => !noted.has(unit.pr)).length
    return '| ' + [local(from) + ' 至 ' + local(to - DAY), units.length,
      units.length ? `${percent(again.length, units.length)}（${again.length}）${to + 7 * DAY > until ? ' 未满 7 天' : ''}` : '无数据',
      online ? `${percent(clean, reviewed.length)}（${clean}/${reviewed.length}）` : '未取得',
      online ? `${percent(lost.length, comments.length)}（${lost.length}/${comments.length}）` : '未取得', query, size].join(' | ') + ' |'
  })
  const table = ['| 周 | 合并数 | 7 天返工率 | 首次审查通过率 | 丢失语义占审查意见 | 直接构造查询 | 紧贴行数上限 |', '| --- | --- | --- | --- | --- | --- | --- |', ...rows]
  const repeated = groups.filter(g => g.id !== '未归类' && g.comments.length + g.fixes.length >= 2)
  const other = groups.find(g => g.id === '未归类')
  const show = item => (item.pr ? '#' + item.pr : item.sha.slice(0, 8)) + ' ' + item.title.slice(0, 110)
  const report = [
    `# 主线巡检 ${local(since)} 至 ${local(until)}`, '',
    `基线 ${base.slice(0, 8)}，当前 ${head.slice(0, 8)}，合并 ${history.units.filter(within(since, until)).length} 次。报告只提出问题，由人决定处理哪一类。`, '',
    ...(missing.length ? ['**没有取到：' + missing.join('；') + '。相关部分不完整，不能当作没有问题。**', ''] : []),
    '## 重复出现的问题', '',
    repeated[0] ? `本期最多的是「${repeated[0].id}」，建议优先处理。${CATEGORIES.find(c => c.id === repeated[0].id).hint}。` : '没有出现两次以上的问题。', '',
    ...repeated.flatMap(g => [`### ${g.id}（审查意见 ${g.comments.length}，修复提交 ${g.fixes.length}）`, '', ...list([...g.fixes, ...g.comments].map(show)), '']),
    ...(other ? [`### 未归类（${other.comments.length + other.fixes.length}）`, '', '分类依据是标题关键词，请人工浏览。同类问题出现两次时，在脚本的 `CATEGORIES` 中补一类。', '', ...list([...other.fixes, ...other.comments].map(show), 30), ''] : []),
    '## 合并后 7 天内被修复', '', ...list(reworked.sort((a, b) => b.fixedBy.length - a.fixedBy.length)
      .map(unit => label(unit) + '，由 ' + unit.fixedBy.map(f => `${f.unit.pr ? '#' + f.unit.pr : f.unit.sha.slice(0, 8)}（${f.lines} 行）`).join('、') + ' 修复'), 30), '',
    '## 数量变化', '', '| 项目 | 之前 | 现在 | 变化 |', '| --- | --- | --- | --- |',
    ...counts.map(([id, a, b]) => `| ${id} | ${a ?? '无'} | ${b ?? '无'} | ${a === null || b === null ? '无法比较' : b > a ? '+' + (b - a) : b - a} |`), '',
    `## 新进入行数上限 95% 的文件（${NEAR} 行以上，上限 ${MAX_LINES}）`, '', ...list(near.map(([path, size]) => `${path} ${size} 行`)), '',
    '## 新增的重复私有方法（名称和内容都相同）', '', ...list(copies.map(([key, paths]) => key.split(' ')[0] + '：' + [...paths].map(p => p.split('/').at(-1)).join('、'))), '',
    '## 定时任务', '', ...(nights ? [`共 ${nights.total} 次，失败 ${nights.failed.length} 次。`, '', ...list(nights.failed.map(r => `${r.name} ${r.at.slice(0, 10)} ${r.jobs || r.conclusion} ${r.url}`))] : ['未取得']), '',
    '## 每周指标', '', ...table, '',
  ].join('\n')
  if (o.out) writeFileSync(o.out, report)
  else console.log(report)
  if (o.record) {
    if (!existsSync(o.record)) throw new Error('记录文件不存在 ' + o.record)
    if (!online) throw new Error('审查数据没有取全，不写入记录')
    writeFileSync(o.record, record(readFileSync(o.record, 'utf8'), rows))
  }
  if (missing.length) process.exitCode = 2
}

if (process.argv[1] && import.meta.url === pathToFileURL(realpathSync(process.argv[1])).href) {
  main().catch(error => { console.error(error.message); process.exitCode = 1 })
}
