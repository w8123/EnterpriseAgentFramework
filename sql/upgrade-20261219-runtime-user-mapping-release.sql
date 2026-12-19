-- Control: free the unique active slot left behind by older soft deletes.
-- Keep the original deletion time, audit history and all active identities.
UPDATE control_runtime_user_mapping
SET active_marker = NULL, updated_at = updated_at
WHERE status = 'DELETED' AND deleted_at IS NOT NULL AND active_marker = 1;
