import type { IndexField } from '@/types/bizIndex'
import { sample } from './indexModel'

export const languages = ['Java', 'Python', 'Node.js', 'Go', 'C#', 'PHP'] as const
export type Language = typeof languages[number]

export function sdkExamples(language: Language, code: string, fields: IndexField[]) {
  const index = JSON.stringify(code)
  const entries = fields.map(f => {
    const value = f.type === 'string' ? '示例物料' : sample(f)
    return [JSON.stringify(f.name), JSON.stringify(value)]
  })
  const join = (separator: string, convert = (value: string) => value) =>
    entries.map(([key, value]) => key + separator + convert(value)).join(', ')
  const json = join(': ')
  const query = '{"query": "物料", "topK": 5}'
  switch (language) {
    case 'Java': return {
      sync: `// import com.enterprise.ai.reach.sdk.bizindex.ReachBusinessIndex;
ReachBusinessIndex index = client.businessIndex(${index});
java.util.Map<String, Object> fields = new java.util.LinkedHashMap<>();
${entries.map(([k, v]) => `fields.put(${k}, ${v});`).join('\n')}
index.upsert(ReachBusinessIndex.record("M-1", 1L, fields));
index.status("M-1");`,
      search: `index.search("物料", 5);
index.searchVisible("物料", 5,
    ids -> repository.loadVisibleById(currentUser, ids));
index.similar("M-1", 5);`,
      remove: 'index.delete("M-1", 2L);',
    }
    case 'Python': return {
      sync: `index = reach.business_index(${index})
await index.upsert({
    "bizId": "M-1", "revision": 1,
    "fields": {${join(': ', value => value === 'true' ? 'True' : value)}}
})
await index.status("M-1")`,
      search: `matches = await index.search(${query})
rows = await index.search_visible(
    ${query},
    lambda ids: repository.load_visible_by_id(current_user, ids)
)
candidates = await index.similar("M-1", 5)`,
      remove: 'await index.delete("M-1", 2)',
    }
    case 'Node.js': return {
      sync: `const index = reach.businessIndex(${index});
await index.upsert({
  bizId: "M-1", revision: 1,
  fields: {${json}}
});
await index.status("M-1");`,
      search: `const matches = await index.search(${query});
const rows = await index.searchVisible(${query},
  ids => repository.loadVisibleById(currentUser, ids));
const candidates = await index.similar("M-1", 5);`,
      remove: 'await index.delete("M-1", 2);',
    }
    case 'Go': return {
      sync: `index, err := client.BusinessIndex(${index})
if err != nil { return err }
_, err = index.Upsert(ctx, map[string]any{
    "bizId": "M-1", "revision": 1,
    "fields": map[string]any{${json}},
})
if err != nil { return err }
_, err = index.Status(ctx, "M-1")
if err != nil { return err }`,
      search: `_, err = index.Search(ctx, map[string]any${query})
if err != nil { return err }
_, err = index.SearchVisible(ctx, map[string]any${query}, loadVisibleByID)
if err != nil { return err }
_, err = index.Similar(ctx, "M-1", 5)
if err != nil { return err }`,
      remove: `_, err = index.Delete(ctx, "M-1", 2)
if err != nil { return err }`,
    }
    case 'C#': return {
      sync: `var index = indexClient.Index(${index});
await index.UpsertAsync(new {
    bizId = "M-1", revision = 1,
    fields = new System.Collections.Generic.Dictionary<string, object> {
        ${entries.map(([k, v]) => `[${k}] = ${v}`).join(', ')}
    }
});
await index.StatusAsync("M-1");`,
      search: `var matches = await index.SearchAsync(new { query = "物料", topK = 5 });
var rows = await index.SearchVisibleAsync(
    new { query = "物料", topK = 5 },
    (ids, ct) => repo.LoadVisibleByIdAsync(currentUser, ids, ct));
var candidates = await index.SimilarAsync("M-1", 5);`,
      remove: 'await index.DeleteAsync("M-1", 2);',
    }
    case 'PHP': return {
      sync: `$index = $reach->businessIndex(${index});
$index->upsert([
    'bizId' => 'M-1', 'revision' => 1,
    'fields' => [${join(' => ')}]
]);
$index->status("M-1");`,
      search: `$matches = $index->search(['query' => '物料', 'topK' => 5]);
$rows = $index->searchVisible(
    ['query' => '物料', 'topK' => 5],
    fn($ids) => $repo->loadVisibleById($currentUser, $ids)
);
$candidates = $index->similar("M-1", 5);`,
      remove: '$index->delete("M-1", 2);',
    }
  }
}
