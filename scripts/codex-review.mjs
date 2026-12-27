import { execFileSync } from 'node:child_process'
import { pathToFileURL } from 'node:url'

const repository = 'staff-os/agentic-bi'
const context = 'bi-codex-review'
const summary = '<!-- codex-pull-request-review-summary -->'
const marker = /^<!-- codex-review-state:v1 (.+) -->$/m

// 只认可连接器自己发布的结构化摘要。普通留言、表情和旧版本的通过均不算数。
export function verdict(comments, sha) {
  const reports = comments.filter(
    (c) =>
      c.user?.id === 199175422 &&
      c.user.type === 'Bot' &&
      c.performed_via_github_app?.id === 1144995 &&
      c.body?.startsWith(summary),
  )
  if (reports.length !== 1) return ['pending', '等待唯一的 Codex 审查摘要']
  let review
  try {
    review = JSON.parse(reports[0].body.match(marker)?.[1]).code_review
  } catch {
    return ['error', '无法读取 Codex 审查摘要，请检查格式']
  }
  if (!/^[0-9a-f]{40}$/.test(sha) || review?.commit_sha !== sha) {
    return ['pending', '请在 PR 中留言 @codex review，复审当前提交']
  }
  if (review.status !== 'completed') return ['pending', '当前提交的 Codex 审查尚未完成']
  if (review.has_any_findings !== false || review.has_unresolved_findings !== false) {
    return ['failure', '当前审查未通过，请处理意见并重新审查']
  }
  return ['success', '当前提交的 Codex 审查已完成且没有发现问题']
}

function api(path, ...args) {
  const out = execFileSync('gh', ['api', `repos/${repository}/${path}`, ...args], {
    encoding: 'utf8',
    maxBuffer: 16 * 1024 * 1024,
  })
  return JSON.parse(out)
}

// 事件只负责唤醒检查，所有结论都从 GitHub 重新读取，避免旧事件晚到覆盖新结果。
export function reconcile(number, publish, request = api) {
  if (!/^[1-9][0-9]*$/.test(number)) throw new Error('PR 编号不合法')
  const read = () => request(`pulls/${number}`)
  const eligible = (pr) => pr.state === 'open' && pr.base.ref === 'main'
  const pr = read()
  if (!eligible(pr)) return null
  const sha = pr.head.sha
  const pages = request(`issues/${number}/comments?per_page=100`, '--paginate', '--slurp')
  const [state, description] = verdict(pages.flat(), sha)
  const latest = read()
  if (!eligible(latest) || latest.head.sha !== sha) return null
  if (publish) {
    request(
      `statuses/${sha}`,
      '-f',
      `context=${context}`,
      '-f',
      `state=${state}`,
      '-f',
      `description=${description}`,
      '-f',
      `target_url=https://github.com/${repository}/pull/${number}`,
    )
  }
  return { number, sha, state, description }
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const publish = process.argv[3] === '--publish'
  if (
    publish &&
    (process.env.GITHUB_ACTIONS !== 'true' ||
      process.env.GITHUB_REPOSITORY !== repository ||
      process.env.GITHUB_REF !== 'refs/heads/main')
  ) {
    throw new Error('只有本仓库的主线工作流可以发布检查')
  }
  const result = reconcile(process.argv[2], publish)
  console.log(JSON.stringify(result))
  if (!publish && result?.state !== 'success') process.exitCode = 1
}
