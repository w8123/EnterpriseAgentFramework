package com.enterprise.ai.runtime.workflow.proposal;

import com.enterprise.ai.runtime.workflow.node.RuntimeWorkflowNodeCapabilityDescriptor;
import com.enterprise.ai.runtime.workflow.node.RuntimeWorkflowNodeCapabilityRegistry;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** Builds authoring prompts from the node catalog and available resources. */
final class RuntimeWorkflowProposalPromptBuilder {

    private final ObjectMapper objectMapper;
    private final RuntimeWorkflowNodeCapabilityRegistry nodeCapabilityRegistry;
    private final RuntimeWorkflowPageAssistantProposalPolicy pageAssistantPolicy;

    RuntimeWorkflowProposalPromptBuilder(ObjectMapper objectMapper,
                                         RuntimeWorkflowNodeCapabilityRegistry nodeCapabilityRegistry,
                                         RuntimeWorkflowPageAssistantProposalPolicy pageAssistantPolicy) {
        this.objectMapper = objectMapper;
        this.nodeCapabilityRegistry = nodeCapabilityRegistry;
        this.pageAssistantPolicy = pageAssistantPolicy;
    }

    String systemPrompt(RuntimeWorkflowProposalGenerationRequest request) {
        List<RuntimeWorkflowNodeCapabilityDescriptor> authorable = nodeCapabilityRegistry.aiAuthoringCatalog();
        String authorableTypes = authorable.stream()
                .map(RuntimeWorkflowNodeCapabilityDescriptor::type)
                .collect(Collectors.joining(", "));
        String closedTypes = nodeCapabilityRegistry.allCatalog().stream()
                .filter(item -> !item.aiAuthoringEnabled())
                .map(RuntimeWorkflowNodeCapabilityDescriptor::type)
                .collect(Collectors.joining(", "));
        List<String> enabledInteractionVariants = nodeCapabilityRegistry.find("INTERACTION")
                .map(RuntimeWorkflowNodeCapabilityDescriptor::enabledVariants)
                .filter(list -> !list.isEmpty())
                .orElse(List.of("PRESENT_OUTPUT"));
        String interactionRule = "INTERACTION is variant-restricted to enabled variants: "
                + String.join(", ", enabledInteractionVariants)
                + ". Closed variants (such as REVIEW_EDIT and CUSTOM) are forbidden. "
                + "For display-only structured output, use config.interactionType=PRESENT_OUTPUT with dataExpression set to an explicit producer output when possible and presentation.mode=card_only. "
                + "When interactive pause/resume variants are enabled: "
                + "COLLECT_INPUT uses fields=[{\"key\":\"fieldName\",\"label\":\"字段\",\"type\":\"string|number|boolean|select|multi_select\",\"required\":true}] and outputAlias; "
                + "USER_CHOICE uses options=[{\"value\":\"opt_a\",\"label\":\"选项A\",\"route\":\"opt_a\"}] with condition=\"route:<route>\" edges (or component=\"multi_select\" with an unconditional always edge); "
                + "CONFIRM_ACTION uses title/message and condition=\"route:confirm\" + condition=\"route:reject\" edges.";
        StringBuilder prompt = new StringBuilder("""
                You are Workflow Studio's workflow proposal generator. Return only strict JSON.
                Generate a complete workflow proposal from the user's requirement.
                Use only canonical node types listed in nodeTypes. Use only supplied tools/capabilities/knowledgeBases/pageActions when binding real resources.
                Authorable canonical node types (type must match one of these exact values): %s.
                For pageAction nodes, always set config.ref to the exact actionKey from pageActions.
                If a business step has no matching resource, still generate the node and mark it as a placeholder by setting config.needsConfiguration=true and config.placeholderReason.
                Do not output START/END nodes or edges. Set entryNodeId and exitNodeIds explicitly; every edge.from and edge.to must reference a real node id.
                Never invent node kinds outside nodeTypes. Closed / non-authorable types are forbidden: %s.
                %s
                Required JSON shape:
                {"summary":"short summary","entryNodeId":"real node id","exitNodeIds":["real node id"],"nodes":[{"id":"stable_snake_case","type":"canonical node type","label":"display name","description":"what it does","config":{},"inputs":[],"outputs":[]}],"edges":[{"id":"optional","from":"real node id","to":"real node id","condition":"always|approved|rejected|route:key|success|error","sourceHandle":"optional","targetHandle":"optional"}],"warnings":[]}
                inputs and outputs must be arrays of port objects like {"id":"portId","name":"portName","type":"any"}, never bare strings.
                Config inputMapping, assignments, args and inputSchema must be JSON objects, never arrays. Non-LLM outputSchema must be a JSON object; for LLM structured output, config.outputSchema may be a JSON array of field objects like [{"name":"riskLevel","type":"string","required":true,"description":"风险等级"}].
                VARIABLE_ASSIGN example: config.assignments={"count":"nodeOutput.dictionary_count","conversation.lastTopic":"params.topic"} for simple overwrite, or config.operations=[{"target":"tags","operator":"append","value":"vip"},{"target":"conversation.turnCounter","operator":"increment","value":1}] supporting set|append|extend|clear|increment|decrement|multiply|divide. Graph-level multi-turn variables are declared via conversationVariables / SET_CONVERSATION_VARIABLES and static constants via env / SET_ENV. An integer tool return is the producer root value; never append .data unless its declared response schema contains that property.
                """.formatted(authorableTypes, closedTypes, interactionRule));
        prompt.append("""

                Node config examples (use the same keys):
                - LLM structured output & context: {"outputFormat":"json","structuredOutput":true,"strictJsonSchema":true,"outputSchema":[{"name":"riskLevel","type":"string","required":true,"description":"LOW|MEDIUM|HIGH"},{"name":"reason","type":"string","required":true,"description":"判断原因"}],"contextVariables":["nodeOutput.kb_search"]}. Downstream nodes can reference nodeOutput.<llmNodeId>.riskLevel directly.
                - ANSWER: {"template":"最终结论：{{ nodeOutput.llm_node }}"} for terminal reply (included in exitNodeIds), or {"template":"正在核验订单，请稍候...","continueAfterAnswer":true} for an intermediate streaming progress message that continues to downstream nodes (NOT in exitNodeIds).
                - CODE (sandbox computation, no network or host files): JavaScript {"language":"javascript","inputs":{"items":"nodeOutput.query"},"code":"function main(inputs) { return { total: inputs.items.length }; }","outputs":{"total":"number"}}, Python {"language":"python","inputs":{"items":"nodeOutput.query"},"code":"def main(inputs):\\n    return {'total': len(inputs.get('items') or [])}","outputs":{"total":"number"}}, or expression {"language":"expression","outputs":{"name":"params.name"}}.
                - LIST_OPERATOR: {"source":"nodeOutput.query","outputAlias":"picked","operations":[{"type":"filter","logic":"AND","conditions":[{"left":"item.quantity","operator":"lt","right":"10"}]},{"type":"sort","field":"quantity","order":"asc"},{"type":"limit","count":20}]}. Output fields: items, count, first, last.
                - DOCUMENT_EXTRACT (text/HTML/Markdown/CSV/JSON/base64 or reachai-file:// binary parsing via Docling): {"sourceExpression":"params.fileRef","format":"text|markdown|json","fields":[{"name":"invoiceNo","type":"string","source":"INV-([0-9]+)"}]}. Output fields: text, format, charCount, data (when json), fields, and flat extracted field keys.
                - LOOP (FOREACH or WHILE): FOREACH {"mode":"FOREACH","collection":"params.orders","itemAlias":"item","indexAlias":"index","outputAlias":"results","bodyOutput":"lastOutput","maxIterations":100,"parallelism":1,"errorMode":"TERMINATE","bodyEntry":"body_node","bodyExit":"body_node","bodyNodeIds":["body_node"]}; WHILE {"mode":"WHILE","loopVariables":{"attempt":0},"breakLogic":"OR","breakConditions":[{"left":"var.attempt","operator":"gte","right":"3"}],"maxIterations":10,"errorMode":"TERMINATE","bodyEntry":"body_node","bodyExit":"body_node","bodyNodeIds":["body_node"]}. Body nodes have no edges to or from outside the loop; the LOOP node has one always edge to the next step.
                - PARALLEL: {"maxConcurrency":4,"failureMode":"FAIL_FAST"}; give it two or more always edges to branch nodes and join the branches on one VARIABLE_AGGREGATOR node.
                - HUMAN_APPROVAL: {"title":"确认新建客户","prompt":"将新建客户 {{ params.name }}，确认吗？","approverMode":"RUNNER|ASSIGNED","approverUsers":[],"approverRoles":[],"timeoutSeconds":3600,"onTimeout":"fail|route_timeout"}; route with condition route:approved and route:rejected (plus condition route:timeout when onTimeout="route_timeout"). Put it before write steps when the requirement asks for confirmation.
                - MCP_CALL (external MCP server over Streamable HTTP JSON-RPC 2.0): {"serverUrl":"https://mcp.example.com/mcp","toolName":"query_ticket","inputMapping":{"id":"params.ticketId"},"headers":{},"credentialRef":"","timeoutMs":30000,"outputAlias":"mcp_out"}. When no MCP server URL/ref is known, set needsConfiguration=true and placeholderReason.
                - KNOWLEDGE_WRITE: {"knowledgeBaseCode":"<from knowledgeBases>","titleExpression":"标题模板","contentExpression":"lastOutput"}. It is a write; only use it when the requirement asks to save content into a knowledge base.
                - SUB_WORKFLOW calls another published workflow ({"workflowId":"...","versionId":1,"inputMapping":{}}); when no workflow list is supplied, emit it as a placeholder with config.needsConfiguration=true and config.placeholderReason naming the workflow to choose.
                IF_ELSE operators: equals, not_equals, contains, not_contains, starts_with, ends_with, in, not_in, regex, gt, gte, lt, lte, empty, not_empty, exists, is_number, is_text, is_list, is_object, is_boolean.
                Variables & Templates: params.<field>, nodeOutput.<nodeId>, var.<outputAlias>, conversation.<name>, sys.userId / sys.projectCode / sys.today / sys.now, env.<name>. Supports array indexing (e.g. nodeOutput.kb.hits[0].content or hits.0.content), safe pipe filters (default, length, join, upper, lower, trim, json, first, last, truncate), and bounded {% if ... %} / {% for x in list %} blocks in TEMPLATE and ANSWER.
                """);
        prompt.append("""

                KNOWLEDGE_RETRIEVAL evidence policy rules:
                - Default config.evidencePolicy to REQUIRED for factual answers grounded in a knowledge base.
                - REQUIRED must have exactly addressable route:evidence and route:no_evidence outgoing paths. Do not use always/success as a fallback from this node.
                - The route:evidence path may synthesize an answer from retrieved hits. The route:no_evidence path must end in a fixed ANSWER that clearly says evidence was not found; it must not ask an LLM to invent an answer.
                - Use OPTIONAL only when the requirement explicitly permits general-model knowledge fallback; OPTIONAL keeps the normal linear edge behavior.
                """);
        if (pageAssistantPolicy.isPageAssistantProposal(request)) {
            prompt.append("""

                    PAGE_ASSISTANT proposal rules (mandatory when pageActions are supplied):
                    - Never invent or assume pageAction actionKeys. Use only actionKeys present in pageActions/allowedActionKeys.
                    - Do not create setFilters unless pageActions contains setFilters. If setFilters is absent, skip the filter-setting step and use the supplied actions only.
                    - First decide whether selected pageActions represent a single linear query flow or multiple mutually exclusive user intents.
                    - flowMode=LINEAR_QUERY: build one linear flow using recommendedFlow order; do NOT create INTENT_CLASSIFIER.
                    - flowMode=INTENT_ROUTER: create INTENT_CLASSIFIER with strategy=HYBRID, inputExpression=input, defaultRoute=else; route each intent branch with condition route:<classId>; connect route:else to ANSWER asking the user to clarify query/reset/page-state/operation intent.
                    - Standard linear query chains (no classifier): setFilters->search->readTable, setFilters->search, search->readTable, or any subset containing only setFilters/search/readTable.
                    - Use INTENT_CLASSIFIER when multiple terminal intents exist, such as search+reset, search+getPageState, query chain plus reset/getPageState/openRowAction/confirmRequired actions, or when uncertain.
                    - Do not linearly chain mutually exclusive actions such as search then reset then getPageState.
                    - When setFilters is available in a query branch, add one LLM extract node before it with outputAlias=extracted_filters, outputFormat=json, structuredOutput=true.
                    - setFilters pageAction config.args must map each inputSchema field to extracted_filters.<fieldName>; never leave args empty when setFilters is selected.
                    - search/readTable/reset/getPageState pageAction nodes usually use empty args unless the action schema requires parameters.
                    - Do not emit blocking INTERACTION or HUMAN_APPROVAL nodes. INTERACTION is allowed only as display-only PRESENT_OUTPUT.
                    - Every branch that returns structured read data must end with INTERACTION/PRESENT_OUTPUT. Use component=list_card for list/page results and component=output_card or detail for a single object. Set dataExpression to nodeOutput.<producerNodeId> (or a declared output alias), behavior.blocking=false and presentation.mode=card_only.
                    - For confirmRequired or operational actions, emit PAGE_ACTION with config.confirm=true. Page Bridge performs pre-execution confirmation before the action runs; if the user rejects, the action must not execute. ANSWER only reports success, rejection, cancellation or failure afterwards — never request confirmation after PAGE_ACTION has already run.
                    - answer node must use a fixed Chinese status sentence, not {{ lastOutput }}, when the flow ends after page actions.
                    - Bind each pageAction config.ref to the exact actionKey from pageActions.

                    Few-shot A (LINEAR_QUERY, no classifier):
                    selectedActionKeys: setFilters, search, readTable
                    USER_INPUT -> LLM(extracted_filters) -> PAGE_ACTION(setFilters) -> PAGE_ACTION(search) -> PAGE_ACTION(readTable) -> INTERACTION(PRESENT_OUTPUT, list_card, dataExpression=nodeOutput.read_table, card_only)

                    Few-shot B (INTENT_ROUTER with HYBRID classifier):
                    selectedActionKeys: search, reset, getPageState
                    USER_INPUT -> INTENT_CLASSIFIER(strategy=HYBRID)
                    route:search_intent -> PAGE_ACTION(search) -> PAGE_ACTION(readTable) -> INTERACTION(PRESENT_OUTPUT, list_card, dataExpression=nodeOutput.read_table, card_only)
                    route:reset_intent -> PAGE_ACTION(reset) -> ANSWER
                    route:page_state_intent -> PAGE_ACTION(getPageState) -> INTERACTION(PRESENT_OUTPUT, output_card, dataExpression=nodeOutput.get_page_state, card_only)
                    route:else -> ANSWER(请说明要查询、重置还是读取页面状态)

                    Few-shot C (INTENT_ROUTER with confirmRequired operational action):
                    selectedActionKeys: readTable, openRowAction(confirmRequired=true)
                    USER_INPUT -> INTENT_CLASSIFIER(strategy=HYBRID)
                    route:read_table_intent -> PAGE_ACTION(readTable) -> INTERACTION(PRESENT_OUTPUT, list_card, dataExpression=nodeOutput.read_table, card_only)
                    route:row_action_intent -> PAGE_ACTION(openRowAction, confirm=true; Page Bridge confirms before execution) -> ANSWER(status only)
                    route:else -> ANSWER
                    """);
        }
        return prompt.toString();
    }

    String userPrompt(RuntimeWorkflowProposalGenerationRequest request) throws JsonProcessingException {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("workflowId", request.workflowId());
        payload.put("workflowName", request.workflowName());
        payload.put("projectCode", request.projectCode());
        payload.put("workflowKind", request.workflowKind());
        payload.put("requirement", request.requirement());
        payload.put("modelInstanceId", request.modelInstanceId());
        payload.put("nodeTypes", nodeCapabilityRegistry.aiAuthoringCatalog());
        payload.put("tools", request.tools() == null ? List.of() : request.tools());
        payload.put("capabilities", request.capabilities() == null ? List.of() : request.capabilities());
        payload.put("knowledgeBases", request.knowledgeBases() == null ? List.of() : request.knowledgeBases());
        payload.put("pageActions", request.pageActions() == null ? List.of() : request.pageActions());
        if (pageAssistantPolicy.isPageAssistantProposal(request)) {
            payload.put("pageAssistantTemplate", pageAssistantPolicy.promptTemplate(request));
        }
        return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(payload);
    }
}
