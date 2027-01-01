import assert from 'node:assert/strict'
import test from 'node:test'
import { changedFolders, changedModules, changedPackages, findings } from './java-check.mjs'

const modules = ['bi-core', 'bi-engine', 'bi-agent']

test('只检查改动的模块，公共配置变化检查全部', () => {
  assert.deepEqual(changedModules(['backend/bi-agent/src/main/java/A.java', 'docs/a.md'], modules), ['bi-agent'])
  assert.deepEqual(changedModules(['backend/bi-agent/src/test/java/ATest.java', 'frontend/a.ts'], modules), [])
  assert.deepEqual(changedModules(['backend/bi-core/pom.xml'], modules), ['bi-core'])
  assert.deepEqual(changedModules(['config/spotbugs/exclude.xml'], modules), modules)
  assert.deepEqual(changedModules(['backend/pom.xml'], modules), modules)
})

test('静态分析限定在改动的包，公共配置或模块依赖变化时分析全部', () => {
  const agent = 'backend/bi-agent/src/main/java/io/staffos/agent/'
  assert.deepEqual(changedPackages([agent + 'B.java', agent + 'A.java', agent + 'nlq/C.java',
    'backend/bi-agent/src/test/java/io/staffos/x/T.java', 'docs/a.md']), ['io.staffos.agent.*', 'io.staffos.agent.nlq.*'])
  for (const path of ['backend/pom.xml', 'backend/bi-agent/pom.xml', 'config/spotbugs/exclude.xml']) {
    assert.deepEqual(changedPackages([agent + 'A.java', path]), [])
  }
})

test('代码规范核对改动的目录并包含测试，规则变化时核对全部', () => {
  const files = ['backend/bi-app/src/main/java/io/staffos/app/A.java', 'backend/bi-app/src/test/java/io/staffos/app/web/T.java', 'docs/a.md']
  assert.deepEqual(changedFolders(files), ['io/staffos/app/*.java', 'io/staffos/app/web/*.java'])
  for (const path of ['backend/pom.xml', 'config/checkstyle/checkstyle.xml']) assert.deepEqual(changedFolders([...files, path]), [])
})

const report = (total, body) => `<BugCollection version='4'>${body}<FindBugsSummary total_classes='2' total_bugs='${total}'></FindBugsSummary></BugCollection>`
const bug = `<BugInstance priority='2' type='NP_NULL'><LongMessage>A&lt;B&gt; is null</LongMessage>
<Class classname='A'><SourceLine start='1' end='90' sourcepath='io/A.java'></SourceLine></Class>
<Method name='read'><SourceLine start='40' end='60' sourcepath='io/A.java'/></Method>
<SourceLine start='47' end='47' sourcepath='io/A.java'></SourceLine></BugInstance>`

test('读出实际出错行，兼容两种引号', () => {
  const expected = [{ type: 'NP_NULL', at: 'io/A.java:47', message: 'A<B> is null' }]
  assert.deepEqual(findings(report(1, bug)), expected)
  assert.deepEqual(findings(report(1, bug).replaceAll("'", '"')), expected)
  assert.deepEqual(findings(report(0, '')), [])
})

test('报告残缺或格式变化时不能当作通过', () => {
  assert.throws(() => findings(report(2, bug)), /无法核对/)
  assert.throws(() => findings(report(1, bug.replaceAll('BugInstance', 'Finding'))), /无法核对/)
  assert.throws(() => findings(''), /无法核对/)
})
