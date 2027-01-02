/**
 * 登录、导航、提问和读取回答的唯一实现。Cucumber 步骤和验收命令共用，
 * 界面改动先让常规回归失败，不会只在排查时才发现命令失效。
 * 不引用 Cucumber，可在普通 Node 进程中使用。
 */
import { expect, type Locator, type Page } from '@playwright/test'

export const E2E_PASSWORD = process.env.BI_AUTH_BOOTSTRAP_PASSWORD ?? 'Admin@123456'

/** Pages of the personal space, by the names the features use. */
export const MINE: Record<string, string> = {
  问数: '新建任务',
  看板: '我的看板',
  分析: '我的分析',
  订阅与告警: '我的订阅',
  我的数据: '我的数据',
}

/** Up to this width the side bar is a drawer behind 打开导航. */
const PHONE = 760

export const onPhone = (page: Page): boolean => (page.viewportSize()?.width ?? Infinity) <= PHONE
export const sidebarDrawer = (page: Page): Locator =>
  page.getByRole('dialog', { name: '工作区导航' })
export const mainNav = (page: Page): Locator => page.getByRole('navigation', { name: '主导航' })
/** The sidebar navigation of the 企业 space. */
export const orgNav = (page: Page): Locator => page.getByRole('navigation', { name: '企业导航' })

/** Shows the side bar on a phone; elsewhere it is always there. */
export async function showSidebar(page: Page): Promise<void> {
  if (!onPhone(page)) return
  const drawer = sidebarDrawer(page)
  if (await drawer.isVisible()) return
  await page.getByRole('button', { name: /^打开导航/ }).click()
  await expect(drawer).toBeVisible()
}

/** Follows a side bar entry; on a phone the drawer closes behind it. */
async function openEntry(page: Page, entry: Locator): Promise<void> {
  await entry.click()
  if (onPhone(page)) await expect(sidebarDrawer(page)).toBeHidden()
  else await expect(entry).toHaveAttribute('aria-current', 'page')
}

/**
 * Opens a page: one of the personal space's side bar entries, or one of the 企业 space's side bar
 * entries (switching to it first).
 */
export async function openTab(page: Page, tab: string): Promise<void> {
  const mine = MINE[tab]
  await showSidebar(page)
  const space = mainNav(page)
  if (mine) {
    await space.getByRole('button', { name: '我的', exact: true }).click()
    const scope =
      mine === '新建任务'
        ? page.getByRole('complementary', { name: '我的' })
        : page.getByRole('navigation', { name: '我的导航' })
    await openEntry(page, scope.getByRole('button', { name: mine }))
    return
  }
  await space.getByRole('button', { name: '企业', exact: true }).click()
  await openEntry(page, orgNav(page).getByRole('button', { name: tab, exact: true }))
}

export async function signIn(page: Page, user: string): Promise<void> {
  await page.getByLabel('账号').fill(user)
  await page.getByLabel('密码', { exact: true }).fill(E2E_PASSWORD)
  await page.getByRole('button', { name: '登录', exact: true }).click()
}

export async function ask(page: Page, question: string): Promise<void> {
  await page.getByRole('textbox', { name: '问题', exact: true }).fill(question)
  const send = page.getByRole('button', { name: '发送' })
  await expect(send).toBeEnabled()
  await send.click()
  await expect(page.locator('.bubble.user', { hasText: question }).last()).toBeVisible()
}

export const latestTurn = (page: Page): Locator => page.locator('.turn').last()
/** 追问气泡先于回答出现。相邻两轮可能有同名列，检查和操作均需等待本轮回答。 */
export const latestAnswer = (page: Page): Locator =>
  latestTurn(page).getByRole('region', { name: '回答' }).last()
export const clarification = (turn: Locator): Locator =>
  turn.getByRole('region', { name: '需要澄清' }).last()

export interface TurnView {
  question: string
  /** done、clarify、confirm、error、stopped、interrupted，到时限仍未结束为 running。 */
  status: string
  clarification?: { question: string; options: string[] }
  answer?: {
    conclusion: string
    understood: string[]
    columns: string[]
    rowCount: number
    /** 最多 20 行，rowCount 是页面上的总行数。 */
    rows: string[][]
  }
  /** 分析计划、报告、对话回复等其他区域的开头文字。 */
  sections?: { name: string; text: string }[]
  errors?: string[]
}

const STATUS = /\b(running|done|clarify|confirm|error|stopped|interrupted)\b/
const inline = (text: string): string => text.replaceAll(/\s+/g, ' ').trim()

/** 等最近一轮结束，再返回页面上的结构化内容。turns 为提问前的轮数，避免读到上一轮。 */
export async function readTurn(page: Page, turns = 0, timeout = 60_000): Promise<TurnView> {
  await expect.poll(() => page.locator('.turn').count(), { timeout }).toBeGreaterThan(turns)
  const turn = latestTurn(page)
  const reply = turn.locator('article.assistant')
  const classes = async () =>
    (await reply
      .last()
      .getAttribute('class', { timeout: 1000 })
      .catch(() => '')) ?? ''
  const status = async () => STATUS.exec(await classes())?.[1] ?? 'running'
  await expect
    .poll(status, { timeout })
    .not.toBe('running')
    .catch(() => undefined)
  const view: TurnView = {
    question: inline(
      await turn
        .locator('.bubble.user')
        .first()
        .innerText()
        .catch(() => ''),
    ),
    status: await status(),
  }
  const card = clarification(turn)
  if (await card.isVisible()) {
    view.clarification = {
      question: inline(await card.locator('p').first().innerText()),
      options: (await card.getByRole('button').allInnerTexts()).map(inline),
    }
  }
  const answer = turn.getByRole('region', { name: '回答' }).last()
  if (await answer.isVisible()) {
    // 默认显示图表时表格行不渲染。
    const asTable = answer.getByRole('button', { name: '表格', exact: true })
    if ((await asTable.count()) && (await asTable.getAttribute('aria-pressed')) !== 'true')
      await asTable.click()
    const table = answer.getByRole('table', { name: '查询结果' })
    const understood = answer.getByRole('list', { name: '理解为' }).getByRole('listitem')
    const rows = table.locator('tbody tr')
    view.answer = {
      conclusion: inline(await answer.locator('.conclusion').innerText()),
      understood: (await understood.allInnerTexts()).map(inline),
      columns: (await table.getByRole('columnheader').allInnerTexts()).map(inline),
      rowCount: await rows.count(),
      rows: await rows.evaluateAll((trs) =>
        trs.slice(0, 20).map((tr) => [...tr.children].map((td) => (td.textContent ?? '').trim())),
      ),
    }
  }
  const sections: { name: string; text: string }[] = []
  for (const region of await turn.locator('section[aria-label], [role=region]').all()) {
    const name = (await region.getAttribute('aria-label')) ?? ''
    if (!name || name === '需要澄清' || name === '回答') continue
    sections.push({ name, text: inline(await region.innerText()).slice(0, 300) })
  }
  if (sections.length) view.sections = sections
  const errors = (await turn.getByRole('alert').allInnerTexts()).map(inline).filter(Boolean)
  if (errors.length) view.errors = errors
  return view
}

/** 点最近一轮澄清里的选项。文字可以只写一部分，但必须恰好命中一项。 */
export async function choose(page: Page, label: string): Promise<void> {
  const buttons = clarification(latestTurn(page)).getByRole('button')
  const options = (await buttons.allInnerTexts()).map(inline)
  const exact = options.indexOf(label)
  const hits = options.flatMap((o, i) => (o.includes(label) ? [i] : []))
  const index = exact >= 0 ? exact : hits.length === 1 ? hits[0] : undefined
  if (index === undefined) {
    throw new Error(
      options.length
        ? `「${label}」命中 ${hits.length} 项，当前选项：${options.join(' | ')}`
        : '最近一轮没有可选的澄清项',
    )
  }
  await buttons.nth(index).click()
}
