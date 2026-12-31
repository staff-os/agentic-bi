// 先完成所有写入 classes 和 JAR 的步骤，再让测试和静态分析只读同一批产物。
import { spawn } from 'node:child_process';
import { mkdtempSync, readFileSync, readdirSync, rmSync, statSync } from 'node:fs';
import { basename, dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { createInterface } from 'node:readline';

const root = dirname(fileURLToPath(import.meta.url));
const flags = process.argv.slice(2);
const preflight = flags.includes('--pre-pr');
if (flags.some(flag => !['--clean', '--ci', '--pre-pr'].includes(flag))
    || (preflight && !(flags.includes('--clean') && flags.includes('--ci')))) {
  throw new Error('用法：node backend/verify.mjs [--clean] [--ci]，预检并行模式需同时指定 --clean --ci --pre-pr');
}
const modules = [...readFileSync(join(root, 'pom.xml'), 'utf8').matchAll(/<module>([\w-]+)<\/module>/g)]
  .map(match => match[1]);
if (!modules.includes('bi-app') || modules.length < 2) throw new Error('无法识别后端模块');

const started = performance.now();
const elapsed = since => ((performance.now() - since) / 1000).toFixed(1) + 's';
const windows = process.platform === 'win32';
// Maven 3.9.16 优先从本次临时仓库解析模块，仍可读取用户已有的依赖缓存。
const repo = mkdtempSync(join(root, '.verify-'));
const common = ['-B', '-ntp', '-Dquality.skip=false', '-Dmaven.repo.local.head=' + basename(repo)];
if (flags.includes('--ci')) common.push('-Pci');

async function maven(label, goals) {
  const start = performance.now();
  console.log(`[${label}] ${goals.join(' ')}`);
  // Windows 的批处理参数仅由固定选项和临时目录名组成，不透传命令行输入。
  const args = [...common, ...goals];
  const child = windows
    ? spawn('cmd.exe', ['/d', '/v:off', '/c', 'mvnw.cmd', ...args], { cwd: root, windowsHide: true })
    : spawn('./mvnw', args, { cwd: root });
  for (const stream of [child.stdout, child.stderr]) {
    createInterface({ input: stream }).on('line', line => console.log(`[${label}] ${line}`));
  }
  await new Promise((resolve, reject) => {
    child.once('error', reject);
    child.once('close', (code, signal) => {
      if (code === 0) resolve();
      else reject(new Error(`${label} 失败（${signal ?? code}）`));
    });
  });
  process.send?.({
    type: 'phase',
    label,
    startMs: Math.round(start - started),
    ms: Math.round(performance.now() - start),
  });
  console.log(`[${label}] 完成，用时 ${elapsed(start)}`);
}

// 插件在找不到测试或覆盖率数据时可能正常退出，旧报告不能充当本轮结果。
function checkReports(since) {
  for (const module of modules) {
    const target = join(root, module, 'target');
    const fresh = file => {
      const info = statSync(join(target, file));
      return info.size > 0 && info.mtimeMs >= since;
    };
    for (const file of ['checkstyle-result.xml', 'spotbugsXml.xml', 'jacoco.exec', 'site/jacoco/jacoco.xml']) {
      if (!fresh(file)) throw new Error(`${module} 未生成本轮 ${file}`);
    }
    const reports = readdirSync(join(target, 'surefire-reports'));
    if (!reports.some(name => /^TEST-.*\.xml$/.test(name) && fresh(join('surefire-reports', name)))) {
      throw new Error(`${module} 未生成本轮测试报告`);
    }
  }
}

try {
  // package 仍会执行 Enforcer、Spotless、测试编译和 Spring Boot 重打包。
  await maven('构建', [...(flags.includes('--clean') ? ['clean'] : []), 'package', 'install:install', '-DskipTests']);
  const since = Date.now();
  // 只在整个反应堆打包和安装成功后通知编排器，避免读取重打包前的 JAR。
  process.send?.({ type: 'packaged' });
  // 沿用 POM 的执行配置，特别是覆盖率阈值、探针范围和 Docker 测试分组。
  const tests = ['jacoco:prepare-agent@prepare-agent',
    'surefire:test@default-test', 'jacoco:report@report', 'jacoco:check@check'];
  // 多进程只能向本次 clean 后的空报告追加。保留每个模块单次 Surefire 发现和完整覆盖率检查。
  function testGroup(label, projects, forks) {
    const options = forks ? ['-DforkCount=' + forks, '-Djacoco.append=true'] : ['-Djacoco.append=false'];
    return maven(label, ['-pl', projects, ...options, ...tests]);
  }
  const groups = preflight
    ? [
        testGroup('应用测试', 'bi-app', 3),
        testGroup('基础测试', '!bi-agent,!bi-domain,!bi-app', 2),
        testGroup('业务测试', 'bi-agent,bi-domain'),
      ]
    : [testGroup('应用测试', 'bi-app'), testGroup('模块测试', '!bi-app')];
  const results = await Promise.allSettled([
    ...groups,
    maven('静态检查', ['checkstyle:check@checkstyle', 'spotbugs:check@spotbugs']),
  ]);
  // 等所有进程结束再移除仓库，保留各路的失败信息。
  const failures = results.filter(result => result.status === 'rejected');
  if (failures.length) throw new Error(failures.map(result => result.reason.message).join('，'));
  checkReports(since);
  console.log(`后端检查通过，共 ${modules.length} 个模块，用时 ${elapsed(started)}`);
} finally {
  if (dirname(repo) === root && /^\.verify-[\w-]{6}$/.test(basename(repo))) {
    rmSync(repo, { recursive: true, force: true, maxRetries: 3 });
  }
}
