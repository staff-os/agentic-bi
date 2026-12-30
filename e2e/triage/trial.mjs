// 只从已核实的 Git 对照提取最小修复候选。外部反馈不能指定补丁内容和写入路径。
import { writeFileSync, mkdirSync } from 'node:fs'
import { join } from 'node:path'
import { profiles, hash, git, observation, requireProof } from './evidence.mjs'

const [key, before, after, out] = process.argv.slice(2)
try {
  requireProof(
    ['precision', 'ranking', 'stream'].includes(key) && out,
    '参数为 后端专项 失败证据 通过证据 新目录',
  )
  const p = profiles[key]
  const red = observation(before, key),
    green = observation(after, key)
  requireProof(
    red.status === 'FAIL' &&
      green.status === 'PASS' &&
      red.source !== green.source &&
      red.probe === green.probe &&
      git('rev-parse', green.version + '^').trim() === red.version,
    '仅提取相邻且已验过的修复',
  )
  const keys = [key, ...p.related]
  for (const id of keys) {
    const a = observation(before, id),
      b = observation(after, id)
    requireProof(
      a.probe === b.probe && a.status === 'FAIL' && b.status === 'PASS' && a.source !== b.source,
      '同组缺少失败到通过的对照',
    )
  }
  const test = 'backend/' + p.module + '/src/test/java/' + p.test.replaceAll('.', '/') + '.java'
  const files = keys.map((k) => profiles[k].source)
  const diff = (paths) =>
    git('diff', '--no-ext-diff', '--no-textconv', red.version, green.version, '--', ...paths)
  const fix = diff(files),
    regression = diff([test])
  requireProof(fix && regression, '缺少修复或回归变更')
  const manifest = {
    keys,
    base: red.version,
    candidate: green.version,
    source: files,
    test,
    fix: hash(fix),
    regression: hash(regression),
    tested: keys.map((k) => observation(after, k).source),
  }
  mkdirSync(out, { mode: 0o700 })
  for (const [file, text] of Object.entries({
    'fix.patch': fix,
    'regression.patch': regression,
    'plan.json': JSON.stringify(manifest, null, 2) + '\n',
  }))
    writeFileSync(join(out, file), text, { flag: 'wx' })
  console.log(JSON.stringify(manifest))
} catch {
  console.error('未生成补丁。检查对照、提交父子关系和输出目录。')
  process.exitCode = 2
}
