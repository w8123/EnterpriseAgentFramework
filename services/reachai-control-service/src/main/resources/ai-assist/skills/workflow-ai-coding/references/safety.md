# Workflow AI Coding Safety

## Publish Boundary

Workflow AI Coding exposes publish only through the project-key protected AI Coding endpoint.

Allowed:

- create draft workflow
- patch draft graph
- validate draft
- debug run
- inspect versions and release readiness
- publish a validated draft through `POST /api/workflows/{workflowId}/ai-coding/publish`

Not allowed for AI tools:

- `POST /api/workflows/{workflowId}/versions/publish`
- any rollback or production rollout action

When `/versions` reports `releaseValidation.valid=true`, pass the reviewed `workflow.updatedAt` as `baseRevision` and call the AI Coding publish endpoint once to create the active workflow version. If validation fails or the requested version already exists, stop and report the exact reason.

## Optimistic Locking

Always include current `workflow.updatedAt` as `baseRevision` when saving patches and publishing. Read the updated revision after a successful save.

If save fails with revision mismatch:

1. re-read `/context`
2. re-apply intended operations against latest draft
3. validate
4. save again

Never blindly overwrite another editor's changes.

## Side Effects

These node types can mutate external systems or data:

- `HTTP_REQUEST`
- `TOOL`
- `MCP_CALL`
- `KNOWLEDGE_WRITE`

Do not treat `runtimeContext.confirmSideEffects` as authorization or `dryRun=true` as a verified sandbox. Check the actual execution policy and request any required human authorization before running a graph that can change business data.

## PAGE_ACTION Safety

`PAGE_ACTION` nodes queue client-side actions. An Embed session id alone does not authorize them. The guarded smoke-test path requires a separately verified business-page token supplied by a human-controlled client, explicit real execution, and page confirmation for each action. Do not collect or pass the token through AI tools. The current smoke path rejects external TOOL and HTTP nodes and has no dry-run sandbox.

Do not claim a PAGE_ASSISTANT workflow is production-ready based only on a successful backend debug run. Verify the real browser interaction, business request and visible result, then report that acceptance through the current workbench task.

## Secrets and Credentials

- Do not embed secrets, tokens, or raw credentials in GraphSpec node config.
- Reference workflow credentials or platform-managed secret bindings when needed.
- Do not paste platform app secrets into prompts, patches, or skill examples.

## Audit Trail

Patch saves and workflow creates are audited via guard decision logs with action codes such as:

- `CREATE`
- `PATCH_SAVE`
- `PUBLISH`

Include a short `reason` when making material changes.

## Error Handling

- `400`: invalid request, validation failure or invalid revision format
- `409`: stale revision. Read the current draft, review the changes and obtain approval before publishing.
- `403`: project permission denied
- `404`: workflow or trace not found

Treat `"trace not found for workflow"` on run detail as cross-workflow access denial, not as invitation to retry with another workflow id.
