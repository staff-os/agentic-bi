#!/usr/bin/env node
/**
 * 限制一个 PR 新增的产品代码行数。测试、文档和生成文件不计入，删除代码不受限。
 * 确实不能拆分时，在任一提交信息末尾写明 `Large-Change: 原因`。
 *
 *   node scripts/pr-size.mjs <基线>            只看已提交的内容，用于预检和 CI
 *   node scripts/pr-size.mjs <基线> --pending  另含暂存、未暂存和未跟踪的改动，用于提交前
 */
import { execFileSync } from 'node:child_process'
import { lstatSync, readFileSync, realpathSync } from 'node:fs'
import { pathToFileURL } from 'node:url'

export const LIMIT = 1000
const IGNORED = [
  /(^|\/)(src\/test|__tests__|__snapshots__|fixtures)\//, /\.(test|spec)\.[cm]?[jt]sx?$/, /(^|\/)test_[^/]+\.py$/, /^e2e\//,
  /^docs\//, /\.md$/, /^\.claude\/skills\//, /(^|\/)package-lock\.json$/, /\.(snap|svg|png|jpg|webp|ico|woff2?)$/,
]

/** 测试、文档和生成文件不算产品代码。 */
export const isProduct = path => !IGNORED.some(pattern => pattern.test(path))

export function measure(numstat) {
  const files = []
  // -z 输出中重命名的路径为空，后面依次跟旧路径和新路径。
  const parts = numstat.split('\0')
  for (let i = 0; i < parts.length; i += 1) {
    const match = parts[i].match(/^(\d+|-)\t(\d+|-)\t([\s\S]*)$/)
    if (!match) continue
    let path = match[3]
    if (!path) { path = parts[i + 2]; i += 2 }
    if (match[1] === '-' || !isProduct(path)) continue
    files.push({ path, added: Number(match[1]) })
  }
  files.sort((a, b) => b.added - a.added)
  return { total: files.reduce((sum, file) => sum + file.added, 0), files }
}

export function reason(messages) {
  return messages.match(/^Large-Change:[ \t]*(\S.{9,})$/m)?.[1].trim() ?? ''
}

/** 未跟踪文件不在 git diff 里，按同样格式补上。二进制文件记为 -，与 numstat 一致。 */
function untracked(git) {
  const top = git('rev-parse', '--show-toplevel').trim()
  return git('-C', top, 'ls-files', '--others', '--exclude-standard', '-z').split('\0').filter(Boolean)
    // 嵌套的工作树只列出目录名，和符号链接一样没有可统计的内容。
    .filter(path => lstatSync(top + '/' + path).isFile()).map(path => {
    const text = readFileSync(top + '/' + path)
    if (text.includes(0)) return '-\t-\t' + path + '\0'
    const lines = text.toString('utf8').split('\n')
    return (lines.length - (lines.at(-1) === '' ? 1 : 0)) + '\t0\t' + path + '\0'
  }).join('')
}

function main(base, option) {
  if (!base || (option && option !== '--pending')) throw new Error('用法：node scripts/pr-size.mjs <基线> [--pending]')
  const git = (...args) => execFileSync('git', args, { encoding: 'utf8', maxBuffer: 64 * 1024 * 1024 })
  const from = git('merge-base', base, 'HEAD').trim()
  const { total, files } = measure(option
    ? git('diff', '--numstat', '-z', '-M', from, '--') + untracked(git)
    : git('diff', '--numstat', '-z', '-M', from, 'HEAD', '--'))
  const note = reason(git('log', '--format=%B', from + '..HEAD'))
  if (total <= LIMIT) return console.log('ok   pr-size（新增产品代码 ' + total + ' 行，上限 ' + LIMIT + '）')
  if (note) return console.log('ok   pr-size（新增产品代码 ' + total + ' 行，已说明原因：' + note + '）')
  for (const file of files.slice(0, 8)) console.error('     ' + String(file.added).padStart(5) + ' ' + file.path)
  throw new Error('新增产品代码 ' + total + ' 行，超过 ' + LIMIT + ' 行。请拆成可以分别评审和回滚的 PR，' +
    '确实不能拆分时在提交信息末尾写明 Large-Change: 原因（不少于 10 个字）')
}

if (process.argv[1] && import.meta.url === pathToFileURL(realpathSync(process.argv[1])).href) {
  try { main(...process.argv.slice(2)) } catch (error) { console.error('FAIL ' + error.message); process.exitCode = 1 }
}
