-- Control owner diagnostic. Read only. No memory text, account IDs or parameter values.
SELECT m.id AS memory_id,
       CASE
         WHEN m.scope_key IS NULL OR (m.project_code IS NULL AND m.scope_key <> 'personal')
              OR (m.project_code IS NOT NULL AND (TRIM(m.project_code) IS NULL OR TRIM(m.project_code) = ''
                  OR m.scope_key <> CONCAT('project:',m.project_code))) THEN 'SCOPE_MISMATCH'
         WHEN m.group_id IS NULL THEN 'UNGROUPED'
         WHEN g.id IS NULL THEN 'MISSING_GROUP'
         WHEN g.tenant_id <> m.tenant_id OR g.owner_domain <> m.owner_domain OR g.owner_id <> m.owner_id
              THEN 'GROUP_OWNER_MISMATCH'
         WHEN g.scope_key <> m.scope_key
              OR (g.project_code IS NULL AND m.project_code IS NOT NULL)
              OR (g.project_code IS NOT NULL AND m.project_code IS NULL)
              OR g.project_code <> m.project_code THEN 'GROUP_SCOPE_MISMATCH'
       END AS reason_code
FROM control_personal_memory m
LEFT JOIN control_personal_memory_group g ON g.id = m.group_id
WHERE m.scope_key IS NULL
   OR (m.project_code IS NULL AND m.scope_key <> 'personal')
   OR (m.project_code IS NOT NULL AND (TRIM(m.project_code) IS NULL OR TRIM(m.project_code) = ''
       OR m.scope_key <> CONCAT('project:',m.project_code)))
   OR g.id IS NULL
   OR g.tenant_id <> m.tenant_id OR g.owner_domain <> m.owner_domain OR g.owner_id <> m.owner_id
   OR g.scope_key <> m.scope_key
   OR (g.project_code IS NULL AND m.project_code IS NOT NULL)
   OR (g.project_code IS NOT NULL AND m.project_code IS NULL)
   OR g.project_code <> m.project_code
ORDER BY m.id;
