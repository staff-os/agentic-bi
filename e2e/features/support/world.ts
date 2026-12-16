import { setWorldConstructor, World } from '@cucumber/cucumber'
import type { Browser, BrowserContext, Page } from '@playwright/test'
import { baseURL } from '../../test-env.ts'

/** One actor: a signed-in user with their own browser context. */
export interface Actor {
  user: string
  context: BrowserContext
  page: Page
}

/**
 * Per-scenario state. Each actor gets a separate BrowserContext so cross-actor scenarios
 * (analyst proposes, steward confirms) never share storage or tokens.
 */
export class BiWorld extends World {
  browser!: Browser
  actors = new Map<string, Actor>()
  current: Actor | null = null
  /** Values a scenario writes down to compare against later (figures, ids). */
  notes = new Map<string, string>()

  get page(): Page {
    if (!this.current) throw new Error('No actor is signed in in this scenario')
    return this.current.page
  }

  async actor(user: string): Promise<Actor> {
    const existing = this.actors.get(user)
    if (existing) {
      this.current = existing
      return existing
    }
    const context = await this.browser.newContext({ baseURL, locale: 'zh-CN' })
    const page = await context.newPage()
    const actor = { user, context, page }
    this.actors.set(user, actor)
    this.current = actor
    return actor
  }

  async closeAll(): Promise<void> {
    for (const a of this.actors.values()) await a.context.close()
    this.actors.clear()
  }
}

setWorldConstructor(BiWorld)
