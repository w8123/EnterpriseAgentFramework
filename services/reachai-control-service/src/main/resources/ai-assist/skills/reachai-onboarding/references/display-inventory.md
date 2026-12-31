# Display inventory and field backfill

Use the optional `--pairs` flag on scan to see literal labels and simple table slots with candidate field evidence. Only unique matching names and labels give CANDIDATE. AMBIGUOUS, LABEL_CONFLICT and UNMATCHED remain in the list. A shared member name cannot confirm a request, path, transformation, input or visibility. No candidate creates a binding.

Run the helper locally with Python 3.10+ in UTF-8 mode. It has no network or publishing step.

1. Select representative source files within the authorized module. Run `python -B scripts/semantic_inventory.py scan <root> <relative-file> ...`. Java/Kotlin annotations and literal Vue, React or JavaScript column declarations produce candidate labels and locators. Inspect comments, dynamic code, duplicate names and actual data flow yourself. For other frameworks, compiled views or dynamic templates, trace the same facts in source and documentation. Keep static, computed, missing and ambiguous items in the inventory.
2. Check each displayed value against the actual handler, parameter transformation, aggregation, response path and raw unit. Keep the list independent of the authorized operations. Record one stable key per component, purpose and scope, independent of the current date and employee. Keep dates and identifiers out of static defaults. Only a confirmed identity transform can use MAPPED. Preserve conflicting evidence for review. Never declare approval, execution or verification from source.
3. Read project semantics and the separate displayInventory pages. Merge complete pages locally only if project ID, code, revision and counts agree. Read the full cards, never the directory summary. Set complete only after checking the chosen scope. Use a normalized schema from the accepted operation, including its envelope. The optional sourceLabels dictionary contains only reviewed labels keyed by exact leaf paths. Do not provide response samples.
4. Prepare a local manifest in the following format. Only supply known operations and public metadata. Set readOnly only after checking the source and accepted side effect.

```json
{
  "projectCode": "demo", "projectId": 1,
  "current": {"projectCode":"demo","projectId":1,"revision":1,"complete":true,"cardCount":0,
              "displayCoverage":{"total":0},"cards":[],"glossary":[],"displayItems":[]},
  "operations": [{
    "qualifiedName":"demo:sales.total", "assetKind":"BUSINESS_METHOD","readOnly":true,
    "resultSchema":{"type":"object","properties":{"total":{"type":"number","description":"销售额"}}},
    "evidence":[{"path":"src/Sales.java","lines":[17]}]
  }],
  "displayItems":[{"key":"overview.total","routePath":"/sales","component":"revenue","purpose":"VALUE",
                   "title":"销售额","status":"PENDING","evidence":[{"path":"src/Sales.vue","lines":[9]}]}]
}
```

Run `python -B scripts/semantic_inventory.py preview <manifest.json>`. Inspect issues and the proposed arguments, which never enable calls. No change produces null arguments. The helper only adds missing labels to simple cards. It preserves existing descriptions, locked entries and already-attested metric cards. Resolve REVIEW_WHOLE_CARD by reviewing the *entire* retained field array and all object bindings against the current contract. If the result is text, verify the transport and upgrade the schema before claiming a structured mapping.

For numeric analysis, first submit reviewed METRIC terms and fieldSemantics with evidence, then re-read. For a MAPPED item include the matching termKey, sourceRevision, component, evidence and exactly one binding with qualifiedName, optional usageKey, path and parameters. Use each parameter's declared name and a source of USER, TIME, PAGE, UPSTREAM, DEFAULT or FIXED. Only a declared usage supplies FIXED values. A page filter is a hint until verified. Never copy server pin hashes. Do not execute formulas or page code.

Preview through reachai_project_semantics_upsert. Check expectedRevision, changed keys, conflicts, locks and actual source coverage. Separate an item being mapped from its authorization for one published assistant and proof of successful same-scope reads. For large inventories process at most 150 cards and 150 items per request, re-reading the latest revision before each batch. Omission does not delete. For an explicitly retired item, preview and confirm the deletion with its key, deleted=true and expectedRevision. Never automatically remove items missing from a partial scan.
