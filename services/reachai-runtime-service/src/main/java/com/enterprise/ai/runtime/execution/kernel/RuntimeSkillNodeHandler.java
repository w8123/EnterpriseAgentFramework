package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract;
import com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract.AttestedSkillSnapshot;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatData;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatRequest;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatRequest.ChatMessage;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatResult;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionCancellation;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.execution.RuntimeWorkflowSkillMaterializerPort;
import com.enterprise.ai.runtime.execution.RuntimeWorkflowSkillMaterializerPort.MaterializedWorkflowSkill;
import com.enterprise.ai.runtime.execution.kernel.RuntimeSkillNodeSupport.NodeWorkspaceState;
import com.enterprise.ai.runtime.execution.kernel.RuntimeSkillNodeSupport.OutputDelivery;
import com.enterprise.ai.runtime.execution.kernel.RuntimeSkillNodeSupport.PreparedInputs;
import com.enterprise.ai.runtime.execution.policy.RuntimeEvalExecutionContext;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.sandbox.OfficeWorkspaceStore;
import com.enterprise.ai.runtime.sandbox.SandboxAdminException;
import com.enterprise.ai.runtime.sandbox.SandboxConsumerService;
import com.enterprise.ai.runtime.sandbox.SandboxSkillContract;
import com.enterprise.ai.runtime.sandbox.SandboxTaskCoordinator;
import com.enterprise.ai.runtime.sandbox.SkillSandboxExecutor.ExecutionRequest;
import com.enterprise.ai.runtime.sandbox.SkillSandboxExecutor.ExecutionResult;
import com.enterprise.ai.runtime.sandbox.SkillSandboxExecutor.ManifestFileSpec;
import com.enterprise.ai.runtime.sandbox.SkillSandboxExecutor.WorkspaceFile;
import com.enterprise.ai.runtime.sandbox.SkillSandboxExecutor.WorkspaceInput;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.enterprise.ai.runtime.execution.kernel.RuntimeSkillNodeSupport.MAX_STDIN_CHARS;
import static com.enterprise.ai.runtime.execution.kernel.RuntimeSkillNodeSupport.NODE_TYPE;
import static com.enterprise.ai.runtime.execution.kernel.RuntimeSkillNodeSupport.TOOL_EXECUTE_SCRIPT;
import static com.enterprise.ai.runtime.execution.kernel.RuntimeSkillNodeSupport.TOOL_READ_FILE;
import static com.enterprise.ai.runtime.execution.kernel.RuntimeSkillNodeSupport.appendBoundedLogs;
import static com.enterprise.ai.runtime.execution.kernel.RuntimeSkillNodeSupport.buildContractOutputCandidate;
import static com.enterprise.ai.runtime.execution.kernel.RuntimeSkillNodeSupport.emitProgress;
import static com.enterprise.ai.runtime.execution.kernel.RuntimeSkillNodeSupport.findEntrypoint;
import static com.enterprise.ai.runtime.execution.kernel.RuntimeSkillNodeSupport.firstText;
import static com.enterprise.ai.runtime.execution.kernel.RuntimeSkillNodeSupport.parseCliArgs;
import static com.enterprise.ai.runtime.execution.kernel.RuntimeSkillNodeSupport.resolveReferenceFiles;
import static com.enterprise.ai.runtime.execution.kernel.RuntimeSkillNodeSupport.resolveRegisteredScripts;
import static com.enterprise.ai.runtime.execution.kernel.RuntimeSkillNodeSupport.text;
import static com.enterprise.ai.runtime.execution.kernel.RuntimeSkillNodeSupport.trimText;
import static com.enterprise.ai.runtime.execution.kernel.RuntimeSkillNodeSupport.truncateToolOutput;
import static com.enterprise.ai.runtime.execution.kernel.RuntimeSkillNodeSupport.validateContractOutputTypes;
import static com.enterprise.ai.runtime.execution.kernel.RuntimeSkillNodeSupport.validateContractTypes;

/**
 * Executes Workflow {@code SKILL} nodes in dual modes:
 * <ul>
 *   <li>{@code SCRIPT}: deterministic execution of reviewed, pinned-version manifest scripts
 *       (including multi-step {@code reachai-sandbox.json} entrypoints).</li>
 *   <li>{@code AI}: bounded model-driven execution reading {@code SKILL.md} and package reference files,
 *       selecting only registered manifest scripts within {@code 1..6} rounds, never arbitrary self-authored code.</li>
 * </ul>
 */
final class RuntimeSkillNodeHandler {

    private final ObjectMapper objectMapper;
    private final RuntimeNodeValueResolver valueResolver;
    private final RuntimeModelUsageTap models;
    private final RuntimeSkillNodeSupport support;
    private volatile RuntimeWorkflowSkillMaterializerPort skillMaterializer;
    private volatile SandboxConsumerService sandboxConsumerService;
    private volatile SandboxTaskCoordinator taskCoordinator;
    private volatile OfficeWorkspaceStore officeWorkspaceStore;
    private volatile RuntimeWorkflowFileResolver workflowFileResolver;

    RuntimeSkillNodeHandler(ObjectMapper objectMapper,
                            RuntimeNodeValueResolver valueResolver,
                            RuntimeModelUsageTap models) {
        this.objectMapper = objectMapper;
        this.valueResolver = valueResolver;
        this.models = models;
        this.support = new RuntimeSkillNodeSupport(objectMapper, valueResolver);
    }

    void setSkillMaterializer(RuntimeWorkflowSkillMaterializerPort skillMaterializer) {
        this.skillMaterializer = skillMaterializer;
    }

    void setSandboxConsumerService(SandboxConsumerService sandboxConsumerService) {
        this.sandboxConsumerService = sandboxConsumerService;
    }

    void setTaskCoordinator(SandboxTaskCoordinator taskCoordinator) {
        this.taskCoordinator = taskCoordinator;
    }

    void setOfficeWorkspaceStore(OfficeWorkspaceStore officeWorkspaceStore) {
        this.officeWorkspaceStore = officeWorkspaceStore;
    }

    void setWorkflowFileResolver(RuntimeWorkflowFileResolver workflowFileResolver) {
        this.workflowFileResolver = workflowFileResolver;
    }

    RuntimeGraphSpecExecutionResult executeSkill(GraphSpec.Node node, RuntimeNodeExecutionContext execution) {
        Map<String, Object> config = WorkflowSandboxNodeContract.effectiveSkillConfig(node.getConfig());
        Map<String, Object> context = execution.variables();
        RuntimeGraphSpecExecutionCancellation cancel = execution.cancellation();
        if (cancel.isCancelled()) {
            return cancelled(node.getId());
        }

        Long skillId = WorkflowSandboxNodeContract.positiveLong(config.get("skillId"));
        Long skillVersionId = WorkflowSandboxNodeContract.positiveLong(config.get("skillVersionId"));
        if (skillId == null || skillVersionId == null) {
            return failure("RUNTIME_GRAPH_SKILL_BINDING_REQUIRED",
                    "Skill 节点必须绑定已发布的 skillId 与 skillVersionId", node.getId());
        }

        String mode = WorkflowSandboxNodeContract.normalizeSkillMode(config.get("mode"));
        if (!WorkflowSandboxNodeContract.SKILL_MODES.contains(mode == null ? "" : mode)) {
            return failure("RUNTIME_GRAPH_SKILL_MODE_INVALID",
                    "Skill 节点 mode 仅支持 SCRIPT 或 AI", node.getId());
        }

        RuntimeEvalExecutionContext evaluation = RuntimeTrustedExecutionContexts.evaluation(context);
        if (evaluation.blocksRawExternalCalls() && WorkflowSandboxNodeContract.SKILL_MODE_SCRIPT.equals(mode)) {
            return evalBlocked(node, evaluation);
        }

        RuntimeWorkflowSkillMaterializerPort materializer = this.skillMaterializer;
        if (materializer == null) {
            return failure("RUNTIME_GRAPH_SKILL_MATERIALIZER_UNAVAILABLE",
                    "当前环境未配置 Skill 包校验与加载服务", node.getId());
        }

        AttestedSkillSnapshot snapshot = AttestedSkillSnapshot.fromMap(
                config.get(WorkflowSandboxNodeContract.ATTESTED_SNAPSHOT_KEY));
        if (snapshot != null && (!skillId.equals(snapshot.skillId()) || !skillVersionId.equals(snapshot.skillVersionId()))) {
            return failure("RUNTIME_GRAPH_SKILL_SNAPSHOT_MISMATCH",
                    "Skill 节点版本绑定与受控快照不一致，请重新保存并发布工作流", node.getId());
        }
        if (snapshot == null) {
            return failure("RUNTIME_GRAPH_SKILL_SNAPSHOT_REQUIRED",
                    "Skill 节点缺少受控发布快照，请通过平台保存或重新发布工作流", node.getId());
        }
        if ((WorkflowSandboxNodeContract.SKILL_MODE_SCRIPT.equals(mode) || snapshot.hasScripts())
                && !snapshot.scriptApproved()) {
            return failure("RUNTIME_GRAPH_SKILL_SCRIPT_NOT_APPROVED", "Skill 脚本未获授权", node.getId());
        }

        WorkflowExecutionIdentity identity = RuntimeTrustedExecutionContexts.identity(context);
        String workflowProjectCode = identity.projectCode();
        String environmentId = WorkflowSandboxNodeContract.normalizeEnvironmentId(config.get("environmentId"));

        Map<String, ManifestFileSpec> manifestFiles = support.parseManifestFiles(snapshot.packageManifestJson());
        if (manifestFiles.isEmpty()) {
            return failure("RUNTIME_GRAPH_SKILL_MANIFEST_INVALID",
                    "Skill 版本清单无效或缺少文件签名记录", node.getId());
        }
        SandboxSkillContract contract;
        try {
            contract = SandboxSkillContract.parse(snapshot.packageManifestJson());
        } catch (SandboxAdminException invalidContract) {
            return failure(invalidContract.code(), invalidContract.getMessage(), node.getId());
        }

        PreparedInputs preparedInputs;
        try {
            preparedInputs = support.prepareInputs(
                    config.get("inputs"), context, identity, workflowFileResolver, officeWorkspaceStore);
        } catch (IllegalArgumentException invalidInput) {
            return failure("RUNTIME_GRAPH_SKILL_INPUT_INVALID", invalidInput.getMessage(), node.getId());
        }

        try (MaterializedWorkflowSkill prepared = "INDEPENDENT".equalsIgnoreCase(snapshot.visibility())
                ? materializer.prepareForWorkflow(snapshot, workflowProjectCode,
                        identity.projectId() == null ? identity.workflowId() : null)
                : materializer.prepare(snapshot, workflowProjectCode)) {
            if (cancel.isCancelled()) {
                return cancelled(node.getId());
            }
            if (WorkflowSandboxNodeContract.SKILL_MODE_SCRIPT.equals(mode)) {
                return executeScriptMode(
                        node, config, context, execution, identity, snapshot, prepared,
                        manifestFiles, contract, environmentId, preparedInputs);
            }
            return executeAiMode(
                    node, config, context, execution, identity, evaluation, snapshot, prepared,
                    manifestFiles, contract, environmentId, preparedInputs);
        } catch (SandboxCancelledException cancelledEx) {
            return cancelled(node.getId());
        } catch (SandboxAdminException sandboxEx) {
            return failure(sandboxEx.code(), sandboxEx.getMessage(), node.getId());
        } catch (IllegalStateException | IllegalArgumentException prepEx) {
            return failure("RUNTIME_GRAPH_SKILL_UNAVAILABLE",
                    firstText(prepEx.getMessage(), "Skill 包校验或加载失败"), node.getId());
        }
    }

    private RuntimeGraphSpecExecutionResult executeScriptMode(
            GraphSpec.Node node,
            Map<String, Object> config,
            Map<String, Object> context,
            RuntimeNodeExecutionContext execution,
            WorkflowExecutionIdentity identity,
            AttestedSkillSnapshot snapshot,
            MaterializedWorkflowSkill prepared,
            Map<String, ManifestFileSpec> manifestFiles,
            SandboxSkillContract contract,
            String environmentId,
            PreparedInputs preparedInputs) {
        if (!snapshot.scriptApproved()) {
            return failure("RUNTIME_GRAPH_SKILL_SCRIPT_NOT_APPROVED",
                    "当前 Skill 节点未获得脚本执行授权（需全局 skill:script:approve 权限）", node.getId());
        }
        String scriptPath = WorkflowSandboxNodeContract.normalizeRelativeScriptPath(config.get("scriptPath"));
        if (!StringUtils.hasText(scriptPath)) {
            return failure("RUNTIME_GRAPH_SKILL_SCRIPT_REQUIRED",
                    "SCRIPT 模式的 Skill 节点必须配置合法的相对脚本路径 scriptPath", node.getId());
        }
        if (!manifestFiles.containsKey(scriptPath)) {
            return failure("RUNTIME_GRAPH_SKILL_SCRIPT_UNLISTED",
                    "脚本未在已审核的 Skill 版本清单中登记：" + scriptPath, node.getId());
        }
        SandboxSkillContract.Entry matchedEntry = findEntrypoint(contract, scriptPath);
        if (!contract.entrypoints().isEmpty() && matchedEntry == null) {
            return failure("RUNTIME_GRAPH_SKILL_ENTRYPOINT_UNDECLARED",
                    "脚本未在 reachai-sandbox.json entrypoints 中声明：" + scriptPath, node.getId());
        }
        if (matchedEntry != null && !matchedEntry.inputs().isEmpty()) {
            String inputError = validateContractTypes(
                    matchedEntry.inputs(), preparedInputs.rawResolved(), preparedInputs.jsonInputs(), "输入");
            if (inputError != null) {
                return failure("RUNTIME_GRAPH_SKILL_CONTRACT_INPUT_INVALID", inputError, node.getId());
            }
        }

        SandboxConsumerService consumer = this.sandboxConsumerService;
        SandboxTaskCoordinator coordinator = this.taskCoordinator;
        if (consumer == null || coordinator == null) {
            return failure("SKILL_SANDBOX_UNAVAILABLE",
                    "Skill 沙箱服务未启用，无法执行脚本", node.getId());
        }

        List<String> steps = matchedEntry != null ? matchedEntry.steps() : List.of(scriptPath);
        List<StepPlan> stepPlans = new ArrayList<>(steps.size());
        for (String stepPath : steps) {
            String normalizedStep = WorkflowSandboxNodeContract.normalizeRelativeScriptPath(stepPath);
            if (normalizedStep == null || !manifestFiles.containsKey(normalizedStep)) {
                return failure("RUNTIME_GRAPH_SKILL_SCRIPT_UNLISTED",
                        "步骤脚本未在已审核的 Skill 清单中登记：" + stepPath, node.getId());
            }
            String stepRuntime = WorkflowSandboxNodeContract.resolveRuntimeForScriptPath(normalizedStep);
            if (stepRuntime == null) {
                return failure("RUNTIME_GRAPH_SKILL_RUNTIME_UNSUPPORTED",
                        "不支持的脚本扩展名：" + normalizedStep, node.getId());
            }
            SandboxTaskCoordinator.BoundTaskPlan boundPlan = consumer.verify(
                    snapshot.identity(), environmentId, stepRuntime, contract.required());
            stepPlans.add(new StepPlan(normalizedStep, stepRuntime, boundPlan));
        }

        NodeWorkspaceState workspaceState = new NodeWorkspaceState(preparedInputs.workspaceFiles());
        Map<String, Object> currentStdinMap = new LinkedHashMap<>(preparedInputs.jsonInputs());
        ExecutionResult lastResult = null;
        List<String> logs = new ArrayList<>();

        for (int i = 0; i < stepPlans.size(); i++) {
            if (execution.cancellation().isCancelled()) {
                return cancelled(node.getId());
            }
            StepPlan plan = stepPlans.get(i);
            String stdin = support.toJsonString(currentStdinMap);
            if (stdin.length() > MAX_STDIN_CHARS) {
                return failure("RUNTIME_GRAPH_SKILL_INPUT_TOO_LARGE",
                        "脚本标准输入超过 256 KiB 上限", node.getId());
            }
            emitProgress(execution.eventSink(), node.getId(), Map.of(
                    "phase", "skill.script.started",
                    "skill", snapshot.identity(),
                    "scriptPath", plan.scriptPath(),
                    "stepIndex", i + 1,
                    "stepCount", stepPlans.size()));

            WorkspaceInput wsInput = workspaceState.nextWorkspaceInput();
            lastResult = coordinator.execute(
                    plan.boundPlan(),
                    identity,
                    snapshot.identity(),
                    plan.scriptPath(),
                    plan.runtime(),
                    () -> {
                        if (execution.cancellation().isCancelled()) {
                            throw new SandboxCancelledException();
                        }
                    },
                    (timeoutMs, maxOutputBytes) -> new ExecutionRequest(
                            snapshot.identity(),
                            snapshot.sourceSha256(),
                            snapshot.contentTreeSha256(),
                            prepared.skillRoot(),
                            List.copyOf(manifestFiles.values()),
                            plan.scriptPath(),
                            plan.runtime(),
                            List.of(),
                            stdin,
                            Map.of(),
                            timeoutMs,
                            maxOutputBytes,
                            wsInput));

            if (execution.cancellation().isCancelled()) {
                return cancelled(node.getId());
            }
            if (StringUtils.hasText(lastResult.stderr())) {
                appendBoundedLogs(logs, plan.scriptPath(), lastResult.stderr());
            }
            if (!lastResult.ok() || lastResult.timedOut() || !Integer.valueOf(0).equals(lastResult.exitCode())) {
                String errCode = lastResult.timedOut()
                        ? "SANDBOX_EXECUTION_TIMEOUT"
                        : firstText(lastResult.errorCode(), "RUNTIME_GRAPH_SKILL_SCRIPT_FAILED");
                String errMsg = firstText(
                        lastResult.errorMessage(),
                        trimText(lastResult.stderr(), 400),
                        "Skill 脚本执行失败（exitCode=" + lastResult.exitCode() + "）：" + plan.scriptPath());
                return failure(errCode, errMsg, node.getId());
            }
            workspaceState.acceptStepOutput(lastResult.workspace());
            Map<String, Object> parsedStepJson = support.tryParseJsonObject(lastResult.stdout());
            if (parsedStepJson != null) {
                currentStdinMap.putAll(parsedStepJson);
            }
            emitProgress(execution.eventSink(), node.getId(), Map.of(
                    "phase", "skill.script.completed",
                    "skill", snapshot.identity(),
                    "scriptPath", plan.scriptPath(),
                    "stepIndex", i + 1,
                    "stepCount", stepPlans.size()));
        }

        String finalStdout = lastResult == null || lastResult.stdout() == null ? "" : lastResult.stdout().trim();
        Map<String, Object> parsedOutput = support.tryParseJsonObject(finalStdout);
        if (matchedEntry != null && !matchedEntry.outputs().isEmpty()) {
            Map<String, Object> validationTarget = buildContractOutputCandidate(parsedOutput, workspaceState.finalOutputs());
            String outputError = validateContractOutputTypes(matchedEntry.outputs(), validationTarget);
            if (outputError != null) {
                return failure("RUNTIME_GRAPH_SKILL_CONTRACT_OUTPUT_INVALID", outputError, node.getId());
            }
        }

        OutputDelivery delivery = support.deliverOutputs(
                workspaceState.finalOutputs(), snapshot, identity, context,
                RuntimeTrustedExecutionContexts.evaluation(context), officeWorkspaceStore);
        Map<String, Object> structured = new LinkedHashMap<>();
        if (parsedOutput != null) {
            structured.putAll(parsedOutput);
        }
        structured.putIfAbsent("skill", snapshot.identity());
        structured.putIfAbsent("version", snapshot.version());
        structured.putIfAbsent("mode", WorkflowSandboxNodeContract.SKILL_MODE_SCRIPT);
        structured.putIfAbsent("scriptPath", scriptPath);
        structured.putIfAbsent("stdout", finalStdout);
        if (!delivery.fileViews().isEmpty()) {
            structured.putIfAbsent("files", delivery.fileViews());
        }
        if (!delivery.artifacts().isEmpty()) {
            structured.put("artifacts", delivery.artifacts());
        }

        String answer = StringUtils.hasText(finalStdout)
                ? finalStdout
                : (!delivery.fileViews().isEmpty()
                        ? "Skill 脚本已生成 " + delivery.fileViews().size() + " 个文件"
                        : support.toJsonString(structured));

        Map<String, Object> traceSummary = new LinkedHashMap<>();
        traceSummary.put("skill", snapshot.identity());
        traceSummary.put("version", snapshot.version());
        traceSummary.put("mode", WorkflowSandboxNodeContract.SKILL_MODE_SCRIPT);
        traceSummary.put("scriptPath", scriptPath);
        traceSummary.put("stepCount", stepPlans.size());
        traceSummary.put("outputFileCount", delivery.fileViews().size());
        if (lastResult != null && StringUtils.hasText(lastResult.backend())) {
            traceSummary.put("sandboxBackend", lastResult.backend());
        }
        if (StringUtils.hasText(environmentId)) {
            traceSummary.put("environmentId", environmentId);
        }
        return support.buildSuccessResult(node, snapshot, answer, structured, traceSummary, delivery, logs);
    }

    private RuntimeGraphSpecExecutionResult executeAiMode(
            GraphSpec.Node node,
            Map<String, Object> config,
            Map<String, Object> context,
            RuntimeNodeExecutionContext execution,
            WorkflowExecutionIdentity identity,
            RuntimeEvalExecutionContext evaluation,
            AttestedSkillSnapshot snapshot,
            MaterializedWorkflowSkill prepared,
            Map<String, ManifestFileSpec> manifestFiles,
            SandboxSkillContract contract,
            String environmentId,
            PreparedInputs preparedInputs) {
        String modelInstanceId = resolveModelInstanceId(config, context);
        if (!StringUtils.hasText(modelInstanceId)) {
            return failure("RUNTIME_GRAPH_MODEL_REQUIRED",
                    "AI 模式的 Skill 节点需要配置 modelInstanceId 或工作流默认模型", node.getId());
        }
        Integer maxIterations = WorkflowSandboxNodeContract.strictIterations(config.get("maxIterations"));
        if (maxIterations == null
                || maxIterations < WorkflowSandboxNodeContract.SKILL_MIN_ITERATIONS
                || maxIterations > WorkflowSandboxNodeContract.SKILL_MAX_ITERATIONS) {
            return failure("RUNTIME_GRAPH_SKILL_MAX_ITERATIONS_INVALID",
                    "Skill 节点 maxIterations 必须在 1 到 6 之间", node.getId());
        }

        List<String> allowedScripts = resolveRegisteredScripts(manifestFiles, contract);
        boolean canRunScripts = !allowedScripts.isEmpty() && !evaluation.blocksRawExternalCalls();
        if (!allowedScripts.isEmpty() && !evaluation.blocksRawExternalCalls()) {
            if (!snapshot.scriptApproved()) {
                return failure("RUNTIME_GRAPH_SKILL_SCRIPT_NOT_APPROVED",
                        "当前 Skill 含可执行脚本，AI 模式运行需先获得全局 skill:script:approve 授权", node.getId());
            }
            if (sandboxConsumerService == null || taskCoordinator == null) {
                return failure("SKILL_SANDBOX_UNAVAILABLE",
                        "Skill 沙箱服务未启用，无法执行已登记脚本", node.getId());
            }
            // Fail-fast dependency & runtime verification before spending model tokens.
            Set<String> checkedRuntimes = new LinkedHashSet<>();
            for (String path : allowedScripts) {
                SandboxSkillContract.Entry entry = findEntrypoint(contract, path);
                List<String> steps = entry != null ? entry.steps() : List.of(path);
                for (String step : steps) {
                    String rt = WorkflowSandboxNodeContract.resolveRuntimeForScriptPath(step);
                    if (rt != null && checkedRuntimes.add(rt)) {
                        sandboxConsumerService.verify(snapshot.identity(), environmentId, rt, contract.required());
                    }
                }
            }
        } else if (!allowedScripts.isEmpty() && evaluation.blocksRawExternalCalls()) {
            return evalBlocked(node, evaluation);
        }

        List<String> referenceFiles = resolveReferenceFiles(manifestFiles);
        NodeWorkspaceState workspaceState = new NodeWorkspaceState(preparedInputs.workspaceFiles());
        String rawPrompt = text(config.get("prompt"));
        String renderedPrompt = StringUtils.hasText(rawPrompt)
                ? valueResolver.renderTemplate(rawPrompt, context)
                : valueResolver.userInputText(context);
        if (!StringUtils.hasText(renderedPrompt)) {
            renderedPrompt = "请按照当前 Skill 说明处理输入数据并返回结果。";
        }
        String userContent = preparedInputs.jsonInputs().isEmpty()
                ? renderedPrompt
                : renderedPrompt + "\n\n输入参数 (JSON):\n" + support.toJsonString(preparedInputs.jsonInputs());

        String systemPrompt = support.buildAiSystemPrompt(snapshot, prepared.skillContent(), contract,
                canRunScripts ? allowedScripts : List.of(), referenceFiles, preparedInputs.workspaceFiles());
        JsonNode toolsSchema = support.buildAiToolsSchema(canRunScripts ? allowedScripts : List.of(), referenceFiles);
        boolean hasTools = toolsSchema != null && toolsSchema.isArray() && !toolsSchema.isEmpty();
        JsonNode toolChoice = hasTools ? objectMapper.valueToTree("auto") : null;

        List<ChatMessage> conversation = new ArrayList<>();
        conversation.add(ChatMessage.builder().role("system").content(systemPrompt).build());
        conversation.add(ChatMessage.builder().role("user").content(userContent).build());

        List<Map<String, Object>> scriptCalls = new ArrayList<>();
        List<String> logs = new ArrayList<>();
        int maxScriptCalls = resolvePolicyMaxCalls();
        int scriptCallCount = 0;
        ModelChatData lastData = null;
        int roundsUsed = 0;

        for (int turn = 0; turn <= maxIterations; turn++) {
            if (execution.cancellation().isCancelled()) {
                return cancelled(node.getId());
            }
            boolean allowToolsThisTurn = hasTools && turn < maxIterations && scriptCallCount < maxScriptCalls;
            ModelChatRequest request = ModelChatRequest.builder()
                    .modelInstanceId(modelInstanceId)
                    .messages(conversation)
                    .tools(allowToolsThisTurn ? toolsSchema : null)
                    .toolChoice(allowToolsThisTurn ? toolChoice : null)
                    .build();
            ModelChatResult chatRes = models.chat(context, request);
            if (execution.cancellation().isCancelled()) {
                return cancelled(node.getId());
            }
            if (chatRes != null && chatRes.getCode() != 200) {
                return failure("RUNTIME_GRAPH_SKILL_AI_MODEL_FAILED",
                        firstText(chatRes.getMessage(), "Model service returned status " + chatRes.getCode()),
                        node.getId());
            }
            lastData = chatRes == null ? null : chatRes.getData();
            if (lastData == null) {
                return failure("RUNTIME_GRAPH_SKILL_AI_EMPTY",
                        "AI 模式 Skill 节点模型返回为空", node.getId());
            }
            JsonNode toolCalls = lastData.getToolCalls();
            if (!allowToolsThisTurn || toolCalls == null || !toolCalls.isArray() || toolCalls.isEmpty()) {
                break;
            }
            roundsUsed++;
            conversation.add(ChatMessage.builder()
                    .role("assistant")
                    .content(lastData.getContent())
                    .reasoningContent(lastData.getReasoningContent())
                    .toolCalls(toolCalls)
                    .build());

            for (JsonNode tc : toolCalls) {
                if (execution.cancellation().isCancelled()) {
                    return cancelled(node.getId());
                }
                String callId = tc.path("id").asText("skill_call_" + (scriptCalls.size() + 1));
                String fnName = tc.path("function").path("name").asText("").trim();
                Map<String, Object> argsMap = support.parseToolArguments(tc.path("function").path("arguments").asText("{}"));

                String toolResultJson;
                if (TOOL_EXECUTE_SCRIPT.equals(fnName) && canRunScripts) {
                    if (scriptCallCount >= maxScriptCalls) {
                        toolResultJson = support.toJsonString(Map.of(
                                "ok", false,
                                "errorCode", "SKILL_SCRIPT_CALL_LIMIT",
                                "message", "已达单次运行脚本调用上限：" + maxScriptCalls));
                    } else {
                        scriptCallCount++;
                        toolResultJson = invokeRegisteredScriptFromAi(
                                node, execution, identity, snapshot, prepared, manifestFiles, contract,
                                allowedScripts, environmentId, workspaceState, argsMap, scriptCalls, logs, roundsUsed);
                    }
                } else if (TOOL_READ_FILE.equals(fnName) && !referenceFiles.isEmpty()) {
                    toolResultJson = support.readBundledReferenceFile(prepared.skillRoot(), manifestFiles, referenceFiles, argsMap);
                } else {
                    toolResultJson = support.toJsonString(Map.of(
                            "ok", false,
                            "errorCode", "SKILL_TOOL_FORBIDDEN",
                            "message", "仅允许调用当前 Skill 已登记的工具，禁止执行未登记工具或自编代码：" + fnName));
                }

                conversation.add(ChatMessage.builder()
                        .role("tool")
                        .toolCallId(callId)
                        .name(fnName)
                        .content(truncateToolOutput(toolResultJson))
                        .build());
            }
        }

        String finalAnswer = lastData == null ? null : text(lastData.getContent());
        if (!StringUtils.hasText(finalAnswer)) {
            return failure("RUNTIME_GRAPH_SKILL_AI_EMPTY",
                    "AI 模式 Skill 节点未生成最终结果", node.getId());
        }

        OutputDelivery delivery = support.deliverOutputs(
                workspaceState.finalOutputs(), snapshot, identity, context,
                RuntimeTrustedExecutionContexts.evaluation(context), officeWorkspaceStore);
        Map<String, Object> parsedAnswerJson = support.tryParseJsonObject(finalAnswer);
        Map<String, Object> structured = new LinkedHashMap<>();
        if (parsedAnswerJson != null) {
            structured.putAll(parsedAnswerJson);
        }
        structured.putIfAbsent("answer", finalAnswer);
        structured.putIfAbsent("skill", snapshot.identity());
        structured.putIfAbsent("version", snapshot.version());
        structured.putIfAbsent("mode", WorkflowSandboxNodeContract.SKILL_MODE_AI);
        structured.putIfAbsent("rounds", roundsUsed);
        if (!scriptCalls.isEmpty()) {
            structured.putIfAbsent("scriptCalls", List.copyOf(scriptCalls));
        }
        if (!delivery.fileViews().isEmpty()) {
            structured.putIfAbsent("files", delivery.fileViews());
        }
        if (!delivery.artifacts().isEmpty()) {
            structured.put("artifacts", delivery.artifacts());
        }

        Map<String, Object> traceSummary = new LinkedHashMap<>();
        traceSummary.put("skill", snapshot.identity());
        traceSummary.put("version", snapshot.version());
        traceSummary.put("mode", WorkflowSandboxNodeContract.SKILL_MODE_AI);
        traceSummary.put("rounds", roundsUsed);
        traceSummary.put("maxIterations", maxIterations);
        traceSummary.put("scriptCallCount", scriptCallCount);
        traceSummary.put("outputFileCount", delivery.fileViews().size());
        if (StringUtils.hasText(environmentId)) {
            traceSummary.put("environmentId", environmentId);
        }
        return support.buildSuccessResult(node, snapshot, finalAnswer, structured, traceSummary, delivery, logs);
    }

    private String invokeRegisteredScriptFromAi(
            GraphSpec.Node node,
            RuntimeNodeExecutionContext execution,
            WorkflowExecutionIdentity identity,
            AttestedSkillSnapshot snapshot,
            MaterializedWorkflowSkill prepared,
            Map<String, ManifestFileSpec> manifestFiles,
            SandboxSkillContract contract,
            List<String> allowedScripts,
            String environmentId,
            NodeWorkspaceState workspaceState,
            Map<String, Object> rawArgs,
            List<Map<String, Object>> scriptCalls,
            List<String> logs,
            int round) {
        String requestedPath = WorkflowSandboxNodeContract.normalizeRelativeScriptPath(rawArgs.get("scriptPath"));
        if (requestedPath == null || !allowedScripts.contains(requestedPath) || !manifestFiles.containsKey(requestedPath)) {
            scriptCalls.add(Map.of("round", round, "scriptPath", String.valueOf(rawArgs.get("scriptPath")), "ok", false,
                    "errorCode", "SKILL_SCRIPT_NOT_REGISTERED"));
            return support.toJsonString(Map.of(
                    "ok", false,
                    "errorCode", "SKILL_SCRIPT_NOT_REGISTERED",
                    "message", "禁止执行未登记脚本，仅允许：" + String.join(", ", allowedScripts)));
        }
        List<String> cliArgs;
        try {
            cliArgs = parseCliArgs(rawArgs.get("args"));
        } catch (IllegalArgumentException badArgs) {
            return support.toJsonString(Map.of("ok", false, "errorCode", "SKILL_SCRIPT_ARGS_INVALID", "message", badArgs.getMessage()));
        }
        String stdin = rawArgs.get("stdin") == null ? "" : String.valueOf(rawArgs.get("stdin"));
        if (stdin.length() > MAX_STDIN_CHARS) {
            return support.toJsonString(Map.of("ok", false, "errorCode", "SKILL_SCRIPT_STDIN_TOO_LARGE",
                    "message", "stdin 超过最大长度限制"));
        }

        SandboxSkillContract.Entry entry = findEntrypoint(contract, requestedPath);
        List<String> steps = entry != null ? entry.steps() : List.of(requestedPath);
        ExecutionResult lastRes = null;
        String currentStdin = stdin;

        for (int i = 0; i < steps.size(); i++) {
            String stepPath = WorkflowSandboxNodeContract.normalizeRelativeScriptPath(steps.get(i));
            String runtime = WorkflowSandboxNodeContract.resolveRuntimeForScriptPath(stepPath);
            if (stepPath == null || runtime == null || !manifestFiles.containsKey(stepPath)) {
                return support.toJsonString(Map.of("ok", false, "errorCode", "SKILL_SCRIPT_STEP_INVALID",
                        "message", "步骤脚本无效：" + steps.get(i)));
            }
            SandboxTaskCoordinator.BoundTaskPlan plan;
            try {
                plan = sandboxConsumerService.verify(snapshot.identity(), environmentId, runtime, contract.required());
            } catch (SandboxAdminException verifyFail) {
                scriptCalls.add(Map.of("round", round, "scriptPath", stepPath, "ok", false, "errorCode", verifyFail.code()));
                return support.toJsonString(Map.of("ok", false, "errorCode", verifyFail.code(), "message", verifyFail.getMessage()));
            }
            emitProgress(execution.eventSink(), node.getId(), Map.of(
                    "phase", "skill.ai.script.started",
                    "round", round,
                    "scriptPath", stepPath));
            final String stepStdin = currentStdin;
            final List<String> stepArgs = (i == steps.size() - 1) ? cliArgs : List.of();
            WorkspaceInput wsInput = workspaceState.nextWorkspaceInput();
            lastRes = taskCoordinator.execute(
                    plan,
                    identity,
                    snapshot.identity(),
                    stepPath,
                    runtime,
                    () -> {
                        if (execution.cancellation().isCancelled()) {
                            throw new SandboxCancelledException();
                        }
                    },
                    (timeoutMs, maxOutputBytes) -> new ExecutionRequest(
                            snapshot.identity(),
                            snapshot.sourceSha256(),
                            snapshot.contentTreeSha256(),
                            prepared.skillRoot(),
                            List.copyOf(manifestFiles.values()),
                            stepPath,
                            runtime,
                            stepArgs,
                            stepStdin,
                            Map.of(),
                            timeoutMs,
                            maxOutputBytes,
                            wsInput));
            if (StringUtils.hasText(lastRes.stderr())) {
                appendBoundedLogs(logs, stepPath, lastRes.stderr());
            }
            if (!lastRes.ok() || lastRes.timedOut() || !Integer.valueOf(0).equals(lastRes.exitCode())) {
                Map<String, Object> failRecord = new LinkedHashMap<>();
                failRecord.put("round", round);
                failRecord.put("scriptPath", stepPath);
                failRecord.put("ok", false);
                failRecord.put("exitCode", lastRes.exitCode());
                if (StringUtils.hasText(lastRes.errorCode())) {
                    failRecord.put("errorCode", lastRes.errorCode());
                }
                scriptCalls.add(failRecord);
                Map<String, Object> errPayload = new LinkedHashMap<>();
                errPayload.put("ok", false);
                errPayload.put("scriptPath", stepPath);
                errPayload.put("exitCode", lastRes.exitCode());
                errPayload.put("timedOut", lastRes.timedOut());
                errPayload.put("stdout", lastRes.stdout());
                errPayload.put("stderr", lastRes.stderr());
                if (StringUtils.hasText(lastRes.errorCode())) errPayload.put("errorCode", lastRes.errorCode());
                if (StringUtils.hasText(lastRes.errorMessage())) errPayload.put("errorMessage", lastRes.errorMessage());
                return support.toJsonString(errPayload);
            }
            workspaceState.acceptStepOutput(lastRes.workspace());
            if (StringUtils.hasText(lastRes.stdout()) && support.tryParseJsonObject(lastRes.stdout()) != null) {
                currentStdin = lastRes.stdout();
            }
        }

        List<String> outNames = workspaceState.finalOutputs().stream().map(WorkspaceFile::name).toList();
        scriptCalls.add(Map.of(
                "round", round,
                "scriptPath", requestedPath,
                "ok", true,
                "durationMs", lastRes == null ? 0L : lastRes.durationMs(),
                "outputFiles", outNames));

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("ok", true);
        response.put("scriptPath", requestedPath);
        response.put("exitCode", lastRes == null ? 0 : lastRes.exitCode());
        response.put("stdout", lastRes == null ? "" : lastRes.stdout());
        response.put("stderr", lastRes == null ? "" : lastRes.stderr());
        if (!outNames.isEmpty()) {
            response.put("outputFiles", outNames);
        }
        return support.toJsonString(response);
    }

    private int resolvePolicyMaxCalls() {
        SandboxTaskCoordinator coordinator = this.taskCoordinator;
        if (coordinator != null) {
            try {
                return Math.max(1, coordinator.configStore().currentSnapshot().policy().calls());
            } catch (RuntimeException ignored) {
                return 8;
            }
        }
        return 8;
    }

    private String resolveModelInstanceId(Map<String, Object> config, Map<String, Object> context) {
        String defaultModel = context.containsKey("workflowDefaultModelInstanceId")
                ? text(context.get("workflowDefaultModelInstanceId")) : text(context.get("modelInstanceId"));
        return firstText(text(config.get("modelInstanceId")), defaultModel);
    }

    private RuntimeGraphSpecExecutionResult cancelled(String nodeId) {
        return failure("RUNTIME_GRAPH_CANCELLED", "Workflow execution cancelled", nodeId);
    }

    private RuntimeGraphSpecExecutionResult evalBlocked(GraphSpec.Node node, RuntimeEvalExecutionContext evaluation) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("nodeId", node.getId());
        metadata.put("nodeType", NODE_TYPE);
        metadata.put("evalMode", evaluation.mode().name());
        return new RuntimeGraphSpecExecutionResult(
                false,
                "EVAL_SIDE_EFFECT_BLOCKED",
                "评测只读运行阻断 Skill 沙箱脚本执行",
                node.getId(),
                NODE_TYPE,
                List.of(Map.of("name", "eval-side-effect-blocked", "detail", node.getId())),
                metadata);
    }

    private RuntimeGraphSpecExecutionResult failure(String code, String message, String nodeId) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        if (StringUtils.hasText(nodeId)) metadata.put("nodeId", nodeId);
        metadata.put("nodeType", NODE_TYPE);
        return new RuntimeGraphSpecExecutionResult(false, code, message, nodeId, NODE_TYPE, List.of(), metadata);
    }

    private record StepPlan(
            String scriptPath,
            String runtime,
            SandboxTaskCoordinator.BoundTaskPlan boundPlan) {
    }

    private static final class SandboxCancelledException extends RuntimeException {
    }
}
