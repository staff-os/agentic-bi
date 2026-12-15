import { mkdir, writeFile } from 'node:fs/promises'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import { After, AfterAll, Before, BeforeAll, setDefaultTimeout, Status } from '@cucumber/cucumber'
import { chromium, type Browser } from '@playwright/test'
import { headless, slowMo } from '../../test-env.ts'
import type { BiWorld } from './world.ts'

const artifacts = path.join(
  fileURLToPath(new URL('../..', import.meta.url)),
  'cucumber-report',
  'artifacts',
)
let browser: Browser

setDefaultTimeout(60_000)

BeforeAll(async function () {
  browser = await chromium.launch({ headless, slowMo })
})

AfterAll(async function () {
  await browser?.close()
})

Before(async function (this: BiWorld) {
  this.browser = browser
})

After(async function (this: BiWorld, { pickle, result }) {
  if (result?.status === Status.FAILED) {
    // Keep a screenshot and the DOM of every actor for diagnosis.
    await mkdir(artifacts, { recursive: true })
    const name = pickle.name.replaceAll(/[^\w-]+/g, '-')
    for (const a of this.actors.values()) {
      const png = await a.page.screenshot({ fullPage: true }).catch(() => null)
      if (png) {
        await writeFile(path.join(artifacts, `${name}-${a.user}.png`), png)
        this.attach(png, 'image/png')
      }
      await writeFile(path.join(artifacts, `${name}-${a.user}.html`), await a.page.content())
    }
  }
  await this.closeAll()
})
