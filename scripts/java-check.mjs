#!/usr/bin/env node
/**
 * 提交前只对改动的后端模块运行 SpotBugs，不跑测试，约一分钟。
 * 最常见的命中是对同一个可空访问器先判空再调用一次，应先取局部变量再判空使用。
 *
 *   node scripts/java-check.mjs [基线，默认 origin/main]
 */
import { execFileSync, spawnSync } from 'node:child_process'
import { existsSync, readFileSync, realpathSync, rmSync } from 'node:fs'
import { join } from 'node:path'
import { pathToFileURL } from 'node:url'

/** 公共配置变化影响所有模块，其余只检查改动所在的模块。 */
export function changedModules(paths, modules) {
  if (paths.some(path => path === 'backend/pom.xml' || path.startsWith('config/spotbugs/'))) return modules
  return modules.filter(name => paths.some(path =>
    path.startsWith('backend/' + name + '/src/main/java/') || path === 'backend/' + name + '/pom.xml'))
}

const decode = text => text.replace(/&(lt|gt|quot|apos|amp);/g, (_, name) => ({ lt: '<', gt: '>', quot: '"', apos: "'", amp: '&' })[name])

const attribute = (tag, key) => tag.match(new RegExp('\\s' + key + '=(["\'])([\\s\\S]*?)\\1'))?.[2]

export function findings(xml) {
  const total = Number(attribute(xml.match(/<FindBugsSummary\b[^>]*>/)?.[0] ?? '', 'total_bugs') ?? NaN)
  const bugs = [...xml.matchAll(/(<BugInstance\b[^>]*>)([\s\S]*?)<\/BugInstance>/g)].map(([, tag, body]) => {
    // 类和方法各自也带位置，实际出错行是 BugInstance 的直接子节点。
    const direct = body.replace(/<(Class|Method|Field|LocalVariable|Type)\b[^>]*?(?:\/>|>[\s\S]*?<\/\1>)/g, '')
    const line = direct.match(/<SourceLine\b[^>]*>/)?.[0] ?? body.match(/<SourceLine\b[^>]*>/)?.[0] ?? ''
    return {
      type: attribute(tag, 'type') ?? '?',
      at: (attribute(line, 'sourcepath') ?? '?') + ':' + (attribute(line, 'start') ?? '?'),
      message: decode(body.match(/<LongMessage>([\s\S]*?)<\/LongMessage>/)?.[1] ?? ''),
    }
  })
  // 与报告自带的总数核对，格式变化时报错，不能当成没有问题。
  if (bugs.length !== total) throw new Error('SpotBugs 报告无法核对，总数 ' + total + '，读到 ' + bugs.length)
  return bugs
}

function main(base = 'origin/main') {
  const git = (...args) => execFileSync('git', args, { encoding: 'utf8' }).split('\n').filter(Boolean)
  process.chdir(git('rev-parse', '--show-toplevel')[0])
  const paths = [...git('diff', '--name-only', '--merge-base', base, '--'), ...git('ls-files', '--others', '--exclude-standard')]
  const all = [...readFileSync('backend/pom.xml', 'utf8').matchAll(/<module>([\w-]+)<\/module>/g)].map(match => match[1])
  const modules = changedModules(paths, all)
  if (!modules.length) return console.log('ok   java-check（没有后端代码改动）')
  const report = name => join('backend', name, 'target/spotbugsXml.xml')
  // 先删旧报告，插件没有真正执行时不能拿上一次的结果放行。
  for (const name of modules) rmSync(report(name), { force: true })
  const windows = process.platform === 'win32'
  const goals = ['-B', '-ntp', '-q', 'compile', 'spotbugs:spotbugs@spotbugs', '-pl', modules.join(','), '-am',
    '-Dquality.skip=false']
  const run = windows
    // 部分终端禁止从当前目录查找命令，必须写明相对路径。
    ? spawnSync('cmd.exe', ['/d', '/v:off', '/c', '.\\mvnw.cmd', ...goals], { cwd: 'backend', stdio: 'inherit', windowsHide: true })
    : spawnSync('./mvnw', goals, { cwd: 'backend', stdio: 'inherit' })
  if (run.status !== 0) throw new Error('编译或静态分析没有完成')
  let count = 0
  for (const name of modules) {
    if (!existsSync(report(name))) throw new Error(name + ' 没有生成 SpotBugs 报告')
    for (const bug of findings(readFileSync(report(name), 'utf8'))) {
      count += 1
      console.error('FAIL ' + bug.at + ' ' + bug.type + '\n     ' + bug.message)
    }
  }
  if (count) throw new Error('SpotBugs 发现 ' + count + ' 个问题')
  console.log('ok   java-check（' + modules.join('、') + '）')
}

if (process.argv[1] && import.meta.url === pathToFileURL(realpathSync(process.argv[1])).href) {
  try { main(...process.argv.slice(2)) } catch (error) { console.error('[Java 检查] ' + error.message); process.exitCode = 1 }
}
