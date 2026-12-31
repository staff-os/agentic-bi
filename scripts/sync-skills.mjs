#!/usr/bin/env node
/**
 * .agents/skills 是技能的唯一源稿，Claude Code 只读取 .claude/skills，因此保留一份生成的副本。
 * Windows 检出时默认不还原符号链接，所以复制文件，由检查保证两边一致。
 *
 *   node scripts/sync-skills.mjs           重新生成副本
 *   node scripts/sync-skills.mjs --check   只核对，不一致时失败
 */
import { existsSync, mkdirSync, readFileSync, readdirSync, rmSync, writeFileSync } from 'node:fs'
import { dirname, join, relative, resolve } from 'node:path'
import { pathToFileURL } from 'node:url'

const SOURCE = '.agents/skills'
const TARGET = '.claude/skills'

function files(root, dir) {
  const base = join(root, dir)
  if (!existsSync(base)) return new Map()
  return new Map(readdirSync(base, { recursive: true, withFileTypes: true })
    .filter(entry => entry.isFile())
    .map(entry => join(entry.parentPath, entry.name))
    .map(path => [relative(base, path).replaceAll('\\', '/'), readFileSync(path)]))
}

/** 返回需要写入和删除的相对路径。agents 目录是 Codex 界面配置，不复制。 */
export function differences(root) {
  const source = new Map([...files(root, SOURCE)].filter(([path]) => !/^[^/]+\/agents\//.test(path)))
  const target = files(root, TARGET)
  return {
    source,
    write: [...source].filter(([path, body]) => !target.get(path)?.equals(body)).map(([path]) => path),
    // 只管理 bi- 开头的副本，保留个人另加的技能。
    remove: [...target.keys()].filter(path => path.startsWith('bi-') && !source.has(path)),
  }
}

export function sync(root) {
  const { source, write, remove } = differences(root)
  for (const path of write) {
    mkdirSync(dirname(join(root, TARGET, path)), { recursive: true })
    writeFileSync(join(root, TARGET, path), source.get(path))
  }
  for (const path of remove) rmSync(join(root, TARGET, path))
  return [...write, ...remove]
}

function main([option]) {
  if (option !== '--check') return console.log(`已同步 ${sync('.').length} 个技能文件`)
  const { source, write, remove } = differences('.')
  const stale = [...write, ...remove]
  for (const path of stale) console.error(`FAIL ${TARGET}/${path} 与 ${SOURCE} 不一致`)
  if (stale.length || !source.size) {
    console.error('请修改 .agents/skills 后运行 node scripts/sync-skills.mjs')
    process.exit(1)
  }
  console.log(`ok   skills (${source.size} 个文件)`)
}

if (process.argv[1] && import.meta.url === pathToFileURL(resolve(process.argv[1])).href) main(process.argv.slice(2))
