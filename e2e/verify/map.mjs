import { readFileSync, readdirSync } from 'node:fs'
import { resolve, join } from 'node:path'
import { fileURLToPath } from 'node:url'

const here = fileURLToPath(new URL('.', import.meta.url))
const root = resolve(here, '../features')
const read = (path) => readFileSync(path, 'utf8')
const source = resolve(here, '../../.agents/skills/bi-verify/references/map.md')
export function loadMap(text = read(source)) {
  const seen = new Set()
  const rows = text
    .split(/\r?\n/)
    .filter((l) => /^\| [a-z]/.test(l))
    .map((line) => {
      const parts = line
        .split('|')
        .slice(1, -1)
        .map((s) => s.trim())
      if (parts.length !== 5 || parts.some((x) => !x)) throw Error('地图列不完整 ' + line)
      const [id, keywords, entry, expected, paths] = parts
      const files = paths.split(/\s+/).map((p) => {
        if (!/^[a-z0-9-]+(\/[a-z0-9-]+)*$/.test(p) || seen.has(p))
          throw Error('重复或非法路径 ' + p)
        seen.add(p)
        const content = read(join(root, p + '.feature'))
        const matches = (re) => [...new Set([...content.matchAll(re)].map((m) => m[1]))]
        const scenarios = matches(/^\s*Scenario(?: Outline)?:\s*(.+)$/gm)
        if (!scenarios.length) throw Error('未找到场景 ' + p)
        return {
          path: 'features/' + p + '.feature',
          scenarios,
          tags: matches(/(?:^|\s)(@[\w-]+)/gm),
          actors: matches(/(?:signed in|test portal) as "(\w+)"/g),
        }
      })
      return { id, words: keywords.toLowerCase().split(/\s+/), entry, expected, files }
    })
  if (!rows.length || new Set(rows.map((r) => r.id)).size !== rows.length)
    throw Error('地图为空或编号重复')
  for (const p of readdirSync(root, { recursive: true }).map((p) => p.replaceAll('\\', '/'))) {
    if (p.endsWith('.feature') && !seen.has(p.slice(0, -8))) throw Error('缺少地图 ' + p)
  }
  return rows
}

export function lookup(rows, input) {
  const q = input.trim().toLowerCase()
  const byId = rows.find((r) => r.id === q)
  if (byId) return [byId]
  return rows
    .map((row) => ({
      row,
      score: row.words.reduce((n, w) => n + (q.includes(w) ? w.length : 0), 0),
    }))
    .filter((r) => r.score > 0)
    .sort((a, b) => b.score - a.score)
    .map((v) => v.row)
}
if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const rows = loadMap()
  const q = process.argv.slice(2).join(' ')
  if (!q) console.log(rows.map((r) => r.id + '  ' + r.entry).join('\n'))
  else {
    const results = lookup(rows, q)
    if (!results.length) {
      console.error('未命中，核对地图和实际入口后再验收')
      process.exitCode = 2
    } else console.log(JSON.stringify(results, null, 2))
  }
}
