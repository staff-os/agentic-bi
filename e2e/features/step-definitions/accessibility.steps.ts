import AxeBuilder from '@axe-core/playwright'
import { Then } from '@cucumber/cucumber'
import type { Page } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'

/**
 * Programmatic UI layout invariants checked on every scanned page and dialog to prevent
 * recurring visual regressions (shrink-to-fit page widths, Tailwind `.grid`/`.collapse`
 * collisions, off-center or clipped `<dialog>` modals).
 */
async function assertLayoutInvariants(page: Page): Promise<void> {
  const issues = await page.evaluate(() => {
    const problems: string[] = []
    const vw = window.innerWidth
    const vh = window.innerHeight

    // 1. PageShell width consistency: must fill available container up to 1360px.
    document.querySelectorAll<HTMLElement>('.bi-page-shell').forEach((el) => {
      const rect = el.getBoundingClientRect()
      if (rect.width === 0 || rect.height === 0) return
      const parent = el.parentElement
      const expected = Math.min(parent ? parent.clientWidth : vw, 1360)
      if (Math.abs(rect.width - expected) > 8) {
        problems.push(
          `PageShell width drift: rendered ${Math.round(rect.width)}px, expected ~${Math.round(expected)}px`,
        )
      }
    })

    // 2. Table layout integrity: never turned into CSS grid; thead must span full table width.
    document.querySelectorAll<HTMLTableElement>('table').forEach((table) => {
      const rect = table.getBoundingClientRect()
      if (rect.width === 0 || rect.height === 0) return
      const style = window.getComputedStyle(table)
      if (style.display !== 'table') {
        problems.push(
          `Table "${table.getAttribute('aria-label') ?? ''}" has display="${style.display}" instead of "table"`,
        )
      }
      const thead = table.querySelector('thead')
      if (thead) {
        const thRect = thead.getBoundingClientRect()
        if (thRect.width > 0 && Math.abs(thRect.width - rect.width) > 8) {
          problems.push(
            `Table "${table.getAttribute('aria-label') ?? ''}" thead width (${Math.round(thRect.width)}px) != table width (${Math.round(rect.width)}px)`,
          )
        }
      }
    })

    // 3. Open native dialogs must be centered and fit inside the viewport.
    document.querySelectorAll<HTMLDialogElement>('dialog[open]').forEach((dialog) => {
      const rect = dialog.getBoundingClientRect()
      if (rect.width === 0 || rect.height === 0) return
      const centerX = rect.left + rect.width / 2
      if (Math.abs(centerX - vw / 2) > 12) {
        problems.push(
          `Dialog "${dialog.getAttribute('aria-label') ?? ''}" is off-center (centerX=${Math.round(centerX)}, viewport/2=${Math.round(vw / 2)})`,
        )
      }
      if (rect.top < 0 || rect.bottom > vh + 2) {
        problems.push(
          `Dialog "${dialog.getAttribute('aria-label') ?? ''}" overflows viewport vertically (top=${Math.round(rect.top)}, bottom=${Math.round(rect.bottom)}, vh=${vh})`,
        )
      }
    })

    // 4. Sidebar collapse toggle must never be hidden by Tailwind's `.collapse` utility.
    document
      .querySelectorAll<HTMLButtonElement>(
        'button[aria-label="收起侧栏"], button[aria-label="展开侧栏"]',
      )
      .forEach((btn) => {
        const style = window.getComputedStyle(btn)
        if (style.visibility === 'collapse' || style.visibility === 'hidden') {
          problems.push(`Sidebar toggle button has visibility="${style.visibility}"`)
        }
      })

    // 5. Diagram SVGs (e.g. dataset star schema) must never fall back to raw browser black fill.
    document.querySelectorAll<SVGRectElement>('svg.star rect.node').forEach((node) => {
      const rect = node.getBoundingClientRect()
      if (rect.width === 0 || rect.height === 0) return
      const fill = window.getComputedStyle(node).fill
      if (fill === 'rgb(0, 0, 0)') {
        problems.push('SVG diagram node fell back to unstyled default fill rgb(0, 0, 0)')
      }
    })

    // 6. Native radio/checkbox choice labels must keep control and text horizontal (never stacked by HeroUI `.radio`).
    document
      .querySelectorAll<HTMLLabelElement>('label.bi-choice, label.check, label.radio')
      .forEach((label) => {
        const rect = label.getBoundingClientRect()
        if (rect.width === 0 || rect.height === 0) return
        const style = window.getComputedStyle(label)
        if (style.flexDirection === 'column' || style.flexDirection === 'column-reverse') {
          problems.push(
            `Choice label "${label.textContent?.trim() ?? ''}" has flex-direction="${style.flexDirection}" instead of row`,
          )
        }
      })

    // 7. Side-by-side labelled fields in the same visual row must align at the top (hints must not push controls up).
    document
      .querySelectorAll<HTMLElement>('.row, .field-row, .bi-form-grid-2, .bi-form-grid-3')
      .forEach((row) => {
        const rowRect = row.getBoundingClientRect()
        if (rowRect.width === 0 || rowRect.height === 0) return
        const fields = Array.from(row.children).filter((el): el is HTMLElement =>
          el.classList.contains('field'),
        )
        if (fields.length < 2) return
        const measured = fields
          .map((f) => ({
            label: f.querySelector('label')?.textContent?.trim() ?? '',
            rect: f.getBoundingClientRect(),
          }))
          .filter((x) => x.rect.width > 0 && x.rect.height > 0)
        for (let i = 1; i < measured.length; i++) {
          const prev = measured[i - 1]
          const cur = measured[i]
          if (!prev || !cur) continue
          // Only compare fields placed side-by-side (not wrapped onto a new line).
          if (cur.rect.left > prev.rect.left + 20 && Math.abs(cur.rect.top - prev.rect.top) < 40) {
            if (Math.abs(cur.rect.top - prev.rect.top) > 4) {
              problems.push(
                `Form fields "${prev.label}" (top=${Math.round(prev.rect.top)}px) and "${cur.label}" (top=${Math.round(cur.rect.top)}px) are misaligned in the same row`,
              )
            }
          }
        }
      })

    // 8. Form inputs and selects must never overflow the right edge of their containing form/dialog.
    document.querySelectorAll<HTMLElement>('form, dialog[open]').forEach((container) => {
      const cRect = container.getBoundingClientRect()
      if (cRect.width === 0 || cRect.height === 0) return
      container
        .querySelectorAll<HTMLElement>('input:not([type="hidden"]), select, textarea')
        .forEach((ctrl) => {
          const r = ctrl.getBoundingClientRect()
          if (r.width === 0 || r.height === 0) return
          if (r.right > cRect.right + 4) {
            problems.push(
              `Form control "${ctrl.getAttribute('aria-label') ?? ctrl.id}" overflows its container right edge (${Math.round(r.right)}px > ${Math.round(cRect.right)}px)`,
            )
          }
        })
    })

    return problems
  })

  if (issues.length > 0) {
    throw new Error(`UI layout invariant violations:\n${issues.join('\n')}`)
  }
}

async function waitForSettledAnimations(page: Page): Promise<void> {
  await page.evaluate(async () => {
    const running = document
      .getAnimations()
      .filter(
        (a) => a.playState === 'running' && a.effect?.getComputedTiming().iterations !== Infinity,
      )
    await Promise.all(running.map((a) => a.finished.catch(() => undefined)))
  })
}

Then(
  'the page should have no {string} accessibility violations',
  async function (this: BiWorld, level: string) {
    const tags =
      level === 'AA' ? ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa'] : ['wcag2a', 'wcag21a']
    await waitForSettledAnimations(this.page)
    const result = await new AxeBuilder({ page: this.page }).withTags(tags).analyze()
    const found = result.violations.map((v) => {
      const targets = v.nodes
        .slice(0, 3)
        .map((n) => `${n.target.join(' ')} (${n.failureSummary?.replace(/\s+/g, ' ') ?? ''})`)
        .join('; ')
      return `${v.id} (${v.nodes.length}): ${v.help} -> ${targets}`
    })
    if (found.length > 0) throw new Error(`Accessibility violations:\n${found.join('\n')}`)
    await assertLayoutInvariants(this.page)
  },
)
