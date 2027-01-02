export interface MapRow {
  id: string
  words: string[]
  entry: string
  expected: string
  files: { path: string; scenarios: string[]; tags: string[]; actors: string[] }[]
}
export function loadMap(text?: string): MapRow[]
export function lookup(rows: MapRow[], input: string): MapRow[]
