import { describe, expect, it } from 'vitest'

const componentSources = import.meta.glob<string>('../components/**/*.tsx', {
  query: '?raw',
  import: 'default',
  eager: true,
})

async function readText(relativePath: string): Promise<string> {
  const modName = 'node:fs'
  const fs = (await import(/* @vite-ignore */ modName)) as {
    readFileSync: (file: URL, encoding: string) => string
  }
  return fs.readFileSync(new URL(relativePath, import.meta.url), 'utf8')
}

/**
 * HeroUI v3 (`@heroui/styles`) defines unprefixed structural classes whose layout rules conflict
 * with plain HTML form controls (for example `.radio { display: flex; flex-direction: column }`).
 * Native BI form markup must use `bi-*` primitives (`.bi-choice`, `.bi-choice-group`, etc.)
 * instead of these colliding class names.
 */
const FORBIDDEN_FORM_CLASSES = ['radio', 'radio-group', 'checkbox', 'checkbox-group', 'fieldset']

describe('form layout & CSS collision guardrails', () => {
  it('never uses HeroUI-colliding form class names in TSX components', () => {
    const violations: string[] = []
    const classAttr = /className\s*=\s*(?:"([^"]+)"|'([^']+)'|\{`([^`]+)`\})/g

    expect(Object.keys(componentSources).length).toBeGreaterThan(0)
    for (const [file, content] of Object.entries(componentSources)) {
      let match: RegExpExecArray | null
      while ((match = classAttr.exec(content)) !== null) {
        const raw = (match[1] ?? match[2] ?? match[3] ?? '').replace(/\$\{[^}]*\}/g, ' ')
        const tokens = raw.split(/\s+/).filter(Boolean)
        for (const forbidden of FORBIDDEN_FORM_CLASSES) {
          if (tokens.includes(forbidden)) {
            const line = content.slice(0, match.index).split('\n').length
            violations.push(`${file}:${line} uses forbidden .${forbidden}`)
          }
        }
      }
    }

    expect(violations).toEqual([])
  })

  it('keeps multi-column labelled form rows top-aligned so hints/errors never shift inputs', async () => {
    const modulesCss = await readText('../styles/bi-modules.css')
    const rowRule = /\.field-row,\s*\.row\s*\{([^}]*)\}/.exec(modulesCss)
    expect(rowRule, 'expected .field-row, .row rule in bi-modules.css').not.toBeNull()
    expect(rowRule?.[1]).toContain('align-items: flex-start')
    expect(rowRule?.[1]).not.toContain('align-items: flex-end')
  })

  it('defines bi-* form layout primitives with horizontal choices and top-aligned grids', async () => {
    const componentsCss = await readText('../styles/bi-components.css')
    const choiceRule = /\.bi-choice\s*\{([^}]*)\}/.exec(componentsCss)
    expect(choiceRule).not.toBeNull()
    expect(choiceRule?.[1]).toContain('display: inline-flex')
    expect(choiceRule?.[1]).toContain('flex-direction: row')
    expect(choiceRule?.[1]).toContain('align-items: center')

    const grid2Rule = /\.bi-form-grid-2\s*\{([^}]*)\}/.exec(componentsCss)
    expect(grid2Rule).not.toBeNull()
    expect(grid2Rule?.[1]).toContain('align-items: start')

    const grid3Rule = /\.bi-form-grid-3\s*\{([^}]*)\}/.exec(componentsCss)
    expect(grid3Rule).not.toBeNull()
    expect(grid3Rule?.[1]).toContain('align-items: start')
  })
})
