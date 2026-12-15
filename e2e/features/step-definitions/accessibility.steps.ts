import AxeBuilder from '@axe-core/playwright'
import { Then } from '@cucumber/cucumber'
import type { BiWorld } from '../support/world.ts'

Then(
  'the page should have no {string} accessibility violations',
  async function (this: BiWorld, level: string) {
    const tags =
      level === 'AA' ? ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa'] : ['wcag2a', 'wcag21a']
    const result = await new AxeBuilder({ page: this.page }).withTags(tags).analyze()
    const found = result.violations.map((v) => `${v.id} (${v.nodes.length}): ${v.help}`)
    if (found.length > 0) throw new Error(`Accessibility violations:\n${found.join('\n')}`)
  },
)
