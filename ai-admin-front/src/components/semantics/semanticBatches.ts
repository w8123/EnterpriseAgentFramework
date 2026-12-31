export type SemanticOwner = { projectCode: string; qualifiedName: string }

export function semanticBatches(rows: SemanticOwner[]) {
  const projects = new Map<string, Set<string>>()
  for (const { projectCode, qualifiedName } of rows) {
    if (!projectCode || !qualifiedName) continue
    if (!projects.has(projectCode)) projects.set(projectCode, new Set())
    projects.get(projectCode)!.add(qualifiedName)
  }
  const result: Array<{ projectCode: string; names: string[] }> = []
  for (const [projectCode, names] of projects) {
    let length = 0
    let batch: string[] = []
    for (const name of names) {
      // Bound both the browser URL and the signed internal GET, including repeated parameter names.
      const size = encodeURIComponent(name).length + 20
      if (batch.length && (length + size > 5000 || batch.length >= 150)) {
        result.push({ projectCode, names: batch })
        batch = []
        length = 0
      }
      batch.push(name)
      length += size
    }
    result.push({ projectCode, names: batch })
  }
  return result
}
