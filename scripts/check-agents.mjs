#!/usr/bin/env node
/**
 * 检查根目录 AGENTS.md 与 docs/regression/：
 *   1. 根文件不超过上限。部分工具默认只读取前 32 KiB，超出的规则会被静默截断。
 *   2. 每份领域文档都能从根文件的路由表找到。
 *   3. 引用的本地链接、测试类、测试文件和场景标签仍然存在。
 */
import { execFileSync } from 'node:child_process'
import { createHash } from 'node:crypto'
import { existsSync, readFileSync } from 'node:fs'
import { basename, posix, resolve } from 'node:path'
import { pathToFileURL } from 'node:url'

export const LIMIT = 12 * 1024
const ROOT = 'AGENTS.md'

/** 根文件定义红线，领域表登记每条规则的验证方式。 */
function redlines(root, engineering) {
  const section = root.match(/^## 3\. 跨领域红线\s+([\s\S]*?)^## /m)?.[1] ?? ''
  const expected = [...section.matchAll(/^- \*\*([^*]+)\*\*/gm)].map(match => match[1])
  const table = engineering.match(/^## 跨领域红线与检查\s+([\s\S]*?)(?=^## |(?![\s\S]))/m)?.[1] ?? ''
  const rows = table.split('\n').filter(line => line.startsWith('|')).slice(2)
    .map(line => line.split('|').slice(1, -1).map(value => value.trim()))
  const issues = []
  if (!expected.length || new Set(expected).size !== expected.length) issues.push('AGENTS.md: 跨领域红线缺失或重复')
  for (const name of new Set([...expected, ...rows.map(row => row[0])])) {
    const matches = rows.filter(row => row[0] === name)
    if (!expected.includes(name) || matches.length !== 1 ||
        !/(\b[A-Z]\w*Test\b|[\w-]+\.test\.(?:tsx?|mjs|sh)\b|仅靠审查)/.test(matches[0][1] ?? '')) {
      issues.push('docs/regression/engineering.md: 红线应唯一登记有效检查或仅靠审查 ' + name)
    }
  }
  return issues
}

/** 只持有仓库外的摘要。原文、标注和命中内容都不进入日志。 */
export function checkBlind(files, manifest, read = readFileSync) {
  const digest = data => createHash('sha256').update(data).digest('hex')
  const hashes = new Set(manifest.trim().split(/\s+/))
  if (![...hashes].every(hash => /^[a-f0-9]{64}$/.test(hash))) return ['盲测摘要清单缺失或格式有误']
  const issues = []
  for (const file of files) {
    const data = read(file)
    if (hashes.has(digest(data))) {
      issues.push(file + ': 包含已封存的业务材料')
      continue
    }
    if (data.includes(0)) continue
    // 同时覆盖独立一行的内容和源码、配置内的整句字面量。
    for (const match of data.toString('utf8').matchAll(/(["'`])([^\r\n"'`]{8,})\1|^([^"'`\r\n]{8,})$/gm)) {
      const literal = (match[2] ?? match[3]).normalize('NFKC').trim()
      if (hashes.has(digest(literal))) {
        issues.push(file + ': 含有封存问句，请使用独立示例')
        break
      }
    }
  }
  return issues
}

/** docs 为路径到正文的映射，files 为仓库文件列表，tags 为场景文件中的标签。 */
export function check(docs, files, tags) {
  const issues = []
  const names = new Set(files.map(f => basename(f)))
  const paths = new Set(files)
  for (const f of files) {
    for (let dir = posix.dirname(f); dir !== '.'; dir = posix.dirname(dir)) paths.add(dir)
  }
  const links = (file, text) =>
    [...text.matchAll(/\]\(([^)\s]+)\)/g)]
      .map(m => m[1].split('#')[0])
      .filter(target => target && !/^[a-z]+:/i.test(target))
      .map(target => posix.normalize(posix.join(posix.dirname(file), target)).replace(/\/$/, ''))

  const size = Buffer.byteLength(docs[ROOT])
  if ('docs/regression/engineering.md' in docs) {
    issues.push(...redlines(docs[ROOT], docs['docs/regression/engineering.md']))
  }
  if (size > LIMIT) issues.push(`${ROOT}: ${size} 字节，超过上限 ${LIMIT}，请把领域规则移到 docs/regression/`)
  const routed = new Set(links(ROOT, docs[ROOT]))
  for (const [file, text] of Object.entries(docs)) {
    if (file !== ROOT && !routed.has(file)) issues.push(`${file}: 未列入 ${ROOT} 的路由表`)
    for (const target of new Set(links(file, text))) {
      if (!paths.has(target)) issues.push(`${file}: 链接目标不存在 ${target}`)
    }
    for (const [name] of new Set(text.matchAll(/\b[A-Z][A-Za-z0-9]*Test\b/g))) {
      if (!names.has(name + '.java')) issues.push(`${file}: 测试类不存在 ${name}`)
    }
    for (const [name] of text.matchAll(/(?<![\w/.-])[\w-]+\.test\.(?:tsx?|mjs|sh)\b/g)) {
      if (!names.has(name)) issues.push(`${file}: 测试文件不存在 ${name}`)
    }
    for (const [tag] of text.matchAll(/(?<![\w/@.-])@[a-z][a-z0-9-]*/g)) {
      if (!tags.has(tag)) issues.push(`${file}: 场景标签不存在 ${tag}`)
    }
  }
  return [...new Set(issues)]
}

function main() {
  const files = execFileSync('git', ['ls-files', '-z', '--cached', '--others', '--exclude-standard'], {
    encoding: 'utf8', maxBuffer: 64 * 1024 * 1024,
  }).split('\0').filter(f => f && existsSync(f))
  const docs = Object.fromEntries(
    [ROOT, ...files.filter(f => /^docs\/regression\/.*\.md$/.test(f))].map(f => [f, readFileSync(f, 'utf8')]),
  )
  const tags = new Set(files.filter(f => f.endsWith('.feature'))
    .flatMap(f => readFileSync(f, 'utf8').match(/@[a-z][\w-]*/g) ?? []))
  const issues = check(docs, files, tags)
  if (!docs['docs/regression/engineering.md']) issues.push('docs/regression/engineering.md: 缺少红线清单')
  if (process.env.BI_BLIND_FINGERPRINTS) {
    const manifest = readFileSync(process.env.BI_BLIND_FINGERPRINTS, 'utf8')
    issues.push(...checkBlind(files, manifest))
    if (!issues.length) console.log('ok   已核对仓库外盲测摘要')
  }
  for (const issue of issues) {
    const [file] = issue.split(':')
    console.error(process.env.GITHUB_ACTIONS === 'true' ? `::error file=${file}::${issue}` : `FAIL ${issue}`)
  }
  if (issues.length) process.exit(1)
  console.log(`ok   agents (${ROOT} ${Buffer.byteLength(docs[ROOT])} 字节，${Object.keys(docs).length - 1} 份领域文档)`)
}

if (process.argv[1] && import.meta.url === pathToFileURL(resolve(process.argv[1])).href) main()
