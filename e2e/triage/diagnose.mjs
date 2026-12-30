import { confirmTrial } from './receipt.mjs'
import { isDeepStrictEqual } from 'node:util'
import { readFileSync } from 'node:fs'
import { loadMap, lookup } from '../verify/map.mjs'
import {
  deployment,
  git,
  hash,
  observation,
  portal,
  profiles,
  requireProof,
  revision,
} from './evidence.mjs'

const normalize = (s) => s.toLowerCase().replace(/\s/g, '')
const areas = loadMap()
const notes = {
  formula: '数值公式没有保存结果时未被拦截，核对空缓存与合法零值的区别。',
  projection: '已观察到请求受理后立即读取诊断记录缺失，核对初始记录写入时机与最终状态。',
  dispatch: '异步请求遭拒，检查派发类型、直接请求认证与流恢复对照。',
  precision: '已观察到 9/80000 显示为 0.01%，核对百分比的小数位选择。',
  ranking: '已观察到截断后的 2 个渠道被当作总数，核对截断标志和摘要。',
  stream: '异常从旧订阅传播到 Feed.publish，核对其他订阅和持久化回放的序号。',
  roles: '管理员概览接口 200、入口缺失，核对门户身份恢复时角色写入。',
  choice: '选择库存后再次要求确认原词，核对完整改问和当前轮绑定。',
}
export const action = {
  INVESTIGATE: '按入口补复现条件，核对原始反馈。未有相同证据前不要改代码。',
  NEED_SCOPE: '有多个可能路径或反馈范围超出专项。先核对角色和实际操作，分开调查。',
  BLOCKED: '证据缺失、环境不匹配或版本待核对。补齐并复验，禁止自动放行。',
  EXPECTED: '反例符合预期，不改代码。若期望不同请核对业务口径。',
  NOT_REPRODUCED: '所选条件下未复现。检查实际账号、数据、缓存和版本，不宣称已修复。',
  REPRODUCED: '当前目标仍能复现。按授权补回归、最小修复、重跑同一条件和相邻反例。',
  FIX_VERIFIED: '目标版本已通过相同检查，避免重复修补。单独核对部署和真实站点。',
  RELEASE_GAP: '部署提交的副本仍失败，主线已通过。核对实际站点及发布范围，再按授权交付。',
  REGRESSION: '原版通过而当前目标失败。记录退化范围，新增反例并暂停交付。',
}
function candidates(text) {
  const matches = Object.keys(profiles).filter((k) =>
    profiles[k].match.some((w) => normalize(text).includes(normalize(w))),
  )
  // 功能名本身不代表第二个故障。明确涉及两种症状时仍需拆单。
  return matches.filter((k) => {
    if (k === 'roles' && matches.includes('projection') && !/入口|菜单|角色|权限|登录/.test(text))
      return false
    if (
      k === 'stream' &&
      matches.includes('dispatch') &&
      !/旧连接|旧订阅|收不到回复|卡住|漏消息/.test(text)
    )
      return false
    return true
  })
}
function matchesScope(key, text) {
  const issue = normalize(text)
  const symptoms = {
    formula: /未保存|空值|空缓存|缓存为空|当成零|变成0|当成0/,
    precision:
      /精度|舍入|四舍五入|小数位|小数点|(?:显示|数值|结果)(?:不准|不精确|失真)|为零|显示成0|0[.]01%|9\/80000/,
    ranking: /总数|总量|合计|总共|共.*个|截断|数量|当成全部|误称/,
    stream: /旧连接|旧订阅|中断|断开|断线|卡住|没反应|收不到|漏消息|不更新|无响应/,
    projection: /查不到|不存在|找不到|404|未找到|缺失|立刻|立即/,
    dispatch: /403|401|权限|认证|拒绝|派发失败/,
  }
  if (!Object.hasOwn(symptoms, key)) return true
  if (/配色|字号|字体|账单|计费|扣款|扣费|按钮颜色|乱码/.test(issue)) return false
  if (/(?:精度|旧连接|订阅|排名摘要)(?:是|已)?(?:正确|正常|无误)|(?:可以|能)查到/.test(issue))
    return false
  return symptoms[key].test(issue)
}
function ancestor(a, b) {
  try {
    git('merge-base', '--is-ancestor', a, b)
    return true
  } catch {
    return false
  }
}
function sameProbe(a, b) {
  requireProof(a.probe === b.probe && a.layer === b.layer, '环境或验收逻辑不一致')
  if (a.status !== b.status) {
    requireProof(a.version !== b.version && a.source !== b.source, '相同版本或被测文件给出相反结果')
    if (a.artifacts) requireProof(!isDeepStrictEqual(a.artifacts, b.artifacts), '对照产物相同')
  }
}

export function decide(a, b, d) {
  sameProbe(a, b)
  if (d) {
    sameProbe(d, b)
    sameProbe(a, d)
  }
  if (b.status === 'FAIL') return a.status === 'PASS' ? 'REGRESSION' : 'REPRODUCED'
  if (b.siblings && Object.values(b.siblings).some((v) => v !== 'pass')) return 'BLOCKED'
  if (d?.status === 'FAIL') return 'RELEASE_GAP'
  return a.status === 'FAIL' ? 'FIX_VERIFIED' : 'NOT_REPRODUCED'
}

function scan(key, from, to) {
  const p = profiles[key],
    paths = [p.source, ...p.adjacent, ...p.related.map((k) => profiles[k].source)]
  const changes = git('diff', '--name-only', from, to, '--', ...paths)
    .trim()
    .split('\n')
    .filter(Boolean)
  const history = git('log', '--format=%H', '-n', '8', from + '..' + to, '--', p.source)
    .trim()
    .split('\n')
    .filter(Boolean)
  const locations = []
  for (const path of paths) {
    try {
      const lines = git('show', to + ':' + path).split('\n')
      const n = lines.findIndex((line) => line.includes(p.symbol))
      locations.push({ path, line: n < 0 ? null : n + 1, changed: changes.includes(path) })
    } catch {
      locations.push({ path, missing: true })
    }
  }
  return { locations, history, related: p.related }
}

export function diagnose(input, args = {}) {
  const r = {
    schema: 1,
    created: new Date().toISOString(),
    state: 'BLOCKED',
    layers: {},
    warnings: [],
  }
  function done(state) {
    r.state = state
    r.next = action[state]
    return r
  }
  try {
    requireProof(
      typeof input?.summary === 'string' && input.summary.trim() && input.summary.length <= 3000,
      '需提供简短现象',
    )
    r.intake = hash(JSON.stringify(input))
    if (args.screenshot) {
      const bytes = readFileSync(args.screenshot)
      requireProof(
        bytes.length <= 12 * 1024 * 1024 &&
          (bytes.subarray(0, 8).toString('hex') === '89504e470d0a1a0a' ||
            bytes.subarray(0, 3).toString('hex') === 'ffd8ff'),
        '截图格式或大小不符合要求',
      )
      r.screenshot = hash(bytes)
    }
    const text = input.summary
    r.matches = candidates(text)
    const areaKeys = new Set(
      lookup(areas, text)
        .slice(0, 3)
        .map((v) => v.id),
    )
    for (const id of r.matches) areaKeys.add(profiles[id].area)
    const key = args.profile || (r.matches.length === 1 ? r.matches[0] : null)
    if (key) {
      requireProof(Object.hasOwn(profiles, key), '未知专项')
      areaKeys.add(profiles[key].area)
    }
    r.routes = areas
      .filter((a) => areaKeys.has(a.id))
      .map((a) => ({
        area: a.id,
        entry: a.entry,
        expected: a.expected,
        files: a.files.map((f) => ({ path: f.path, tags: f.tags, actors: f.actors })),
      }))
    if (!key) return done(r.matches.length > 1 ? 'NEED_SCOPE' : 'INVESTIGATE')
    if (r.matches.length !== 1 || !r.matches.includes(key)) return done('NEED_SCOPE')
    const p = profiles[key]
    r.profile = key
    r.expected = p.expected
    r.suggested = [key, ...p.related]
    r.test = p.method
      ? [p.method, p.control]
      : ['choice' === key ? '@clarification-edit' : '@portal-diagnostics']
    r.baseline = revision(args.target || git('rev-parse', 'refs/remotes/origin/main').trim())
    if (args.site) {
      r.site = deployment(args.site)
      r.site.sameRevision = r.site.version === r.baseline
      r.site.onBaselineHistory = ancestor(r.site.version, r.baseline)
    }
    if (
      key === 'roles' &&
      input.role &&
      ((input.role === 'admin' && text.includes('分析师')) ||
        (input.role === 'analyst' && text.includes('管理员')))
    )
      return done('NEED_SCOPE')
    if (
      input.intent === 'entry-hidden' &&
      !/看不到|找不到|不可见|不显示|不见|看不见|没有.{0,10}入口|入口缺失|入口隐藏|没入口/.test(text)
    )
      return done('NEED_SCOPE')
    if (args.trial)
      requireProof(
        args.fixed && args.current && args.incident && p.module,
        '试修须有完整的后端对照',
      )
    if (args.admin || args.analyst) {
      requireProof(key === 'roles' && r.site, '真实门户必须绑定部署快照和门户专项')
      for (const role of ['admin', 'analyst'])
        if (args[role]) r.layers[role] = portal(args[role], r.site, role)
    }
    if (input.layer === 'staffos' && (args.admin || args.analyst)) {
      requireProof(
        !args.incident && !args.current && !args.deployed && !args.fixed,
        '真实登录和模拟验收须分别建单',
      )
      requireProof(
        ['admin', 'analyst'].includes(input.role) &&
          r.layers[input.role] &&
          revision(input.version) === r.site.version,
        '真实反馈缺少同版同角色登录',
      )
      if (input.intent !== 'entry-hidden') return done('NEED_SCOPE')
      r.warnings.push('仅核验该角色的入口和概览接口，不代表其他权限或历史版本')
      return done(input.role === 'analyst' ? 'EXPECTED' : 'NOT_REPRODUCED')
    }
    if (args.preflight && !matchesScope(key, text)) return done('NEED_SCOPE')
    if (!args.incident && !args.current) {
      if (args.deployed || args.fixed) throw Error('缺复现及目标记录')
      return done('INVESTIGATE')
    }
    requireProof(args.incident && args.current, '缺少复现或基线证据')
    requireProof(
      input.layer === (p.module ? 'backend' : key === 'roles' ? 'gateway-simulation' : 'demo'),
      '复现层级不匹配',
    )
    if (
      key === 'choice' &&
      input.intent === 'comparison' &&
      (!/下降的省份|比较期追问/.test(text) || /验收压仓量|期末库存/.test(text))
    )
      return done('NEED_SCOPE')
    if (
      key === 'choice' &&
      input.intent !== 'comparison' &&
      (!/澄清|问|选|确认/.test(text) || !/期末库存|验收压仓量/.test(text))
    )
      return done('NEED_SCOPE')
    if (!matchesScope(key, text)) return done('NEED_SCOPE')
    if (key === 'roles' && !/入口|看不到|找不到|不可见|不显示|不见|看不见/.test(text))
      return done('NEED_SCOPE')
    const a = (r.layers.incident = observation(args.incident, key))
    const b = (r.layers.current = observation(args.current, key))
    requireProof(
      b.version === r.baseline && a.version === revision(input.version),
      '反馈或基线提交不一致',
    )
    requireProof(ancestor(a.version, b.version), '反馈版本不在目标历史中')
    r.scan = scan(key, a.version, b.version)
    if (args.fixed) {
      const f = (r.layers.fixed = observation(args.fixed, key))
      sameProbe(a, f)
      sameProbe(f, b)
      requireProof(
        ancestor(a.version, f.version) && ancestor(f.version, b.version) && f.status === 'PASS',
        '中间修复未经证实',
      )
    }
    if (args.trial) r.trial = confirmTrial(args.trial, key, a, r.layers.fixed)
    if (args.deployed) {
      const dep = (r.layers.deployed = observation(args.deployed, key))
      requireProof(
        r.site?.version === dep.version && r.site.onBaselineHistory,
        '部署提交和副本记录不一致',
      )
    }
    if (r.site && !args.deployed) r.warnings.push('未单独运行部署提交副本，不据此推断发布状态')
    if (!args.site) r.warnings.push('未提供部署快照')
    r.warnings.push(
      p.module ? '后端专项不代表页面、真实网关或线上服务结果' : '模拟环境与真实门户分别判断',
    )
    const state = decide(a, b, r.layers.deployed)
    if (state === 'BLOCKED') r.warnings.push('主用例通过，但关联问题仍失败')
    if (r.site && !r.site.onBaselineHistory)
      r.warnings.push('部署版本不在目标历史上，不能推断待发布')
    if (key === 'roles') {
      const role = input.role
      if (!['admin', 'analyst'].includes(role)) return done('NEED_SCOPE')
      if (role === 'analyst') {
        if (input.intent !== 'entry-hidden') return done('NEED_SCOPE')
        r.warnings.push('仅判定分析师反例。若同批管理员验证失败，须单独追踪。')
        return done('EXPECTED')
      }
    }
    if (key === 'choice' && input.intent === 'comparison') {
      r.warnings.push('仅判定缺少比较期的对照题，其他澄清仍需独立核对。')
      return done('EXPECTED')
    }
    if (a.status === 'FAIL' || b.status === 'FAIL') r.observation = notes[key]
    return done(state)
  } catch (e) {
    r.warnings.push(
      e.constructor === Error && /^[\u4e00-\u9fa5]/.test(e.message)
        ? e.message
        : '记录不可读、来源不明或缺少证据',
    )
    return done('BLOCKED')
  }
}
