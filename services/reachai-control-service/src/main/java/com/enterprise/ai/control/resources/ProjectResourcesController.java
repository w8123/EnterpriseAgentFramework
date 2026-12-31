package com.enterprise.ai.control.resources;

import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.enterprise.ai.common.internalauth.ProjectRequestAuthHeaders;
import com.enterprise.ai.control.client.model.ControlModelChatClient;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.knowledge.CapabilityProjectRequestVerificationGateway;
import com.enterprise.ai.control.knowledge.KnowledgeBizIndexGateway;
import com.enterprise.ai.control.prompt.ControlPromptRegistryService;
import com.enterprise.ai.control.store.ControlProjectStoreService;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Signed project access using server-owned resource bindings. No employee identity is inferred. */
@RestController
@RequestMapping("/api/project-resources/{projectCode}")
public class ProjectResourcesController {

    private static final int DEFAULT_BODY_LIMIT = 80_000;
    private static final int CHAT_BODY_LIMIT = 262_144;
    private static final Set<String> ALLOWED_CHAT_FIELDS = Set.of(
            "alias", "fallbackAliases", "messages", "prompt", "systemPrompt", "temperature", "topP", "maxTokens",
            "stop", "seed", "tools", "toolChoice", "responseFormat", "jsonSchema",
            "strictJsonSchema", "schemaRepairRetries");
    private static final Set<String> ALLOWED_MESSAGE_FIELDS = Set.of(
            "role", "content", "reasoningContent", "toolCalls", "toolCallId", "name", "imageUrls");
    private static final Set<String> ALLOWED_ROLES = Set.of("system", "user", "assistant", "tool");

    private final CapabilityProjectRequestVerificationGateway credentials;
    private final ProjectResourceGrants grants;
    private final ControlModelChatClient models;
    private final KnowledgeBizIndexGateway knowledge;
    private final PlatformAuthAuditService audit;
    private final ObjectMapper json;
    private volatile ControlProjectModelStreamProxy modelStreamProxy;
    private volatile ControlPromptRegistryService promptRegistry;
    private volatile ControlProjectStoreService projectStore;

    public ProjectResourcesController(CapabilityProjectRequestVerificationGateway credentials,
                                      ProjectResourceGrants grants,
                                      ControlModelChatClient models,
                                      KnowledgeBizIndexGateway knowledge,
                                      PlatformAuthAuditService audit,
                                      ObjectMapper json) {
        this.credentials = credentials;
        this.grants = grants;
        this.models = models;
        this.knowledge = knowledge;
        this.audit = audit;
        this.json = json;
    }

    @Autowired(required = false)
    public void setModelStreamProxy(ControlProjectModelStreamProxy modelStreamProxy) {
        this.modelStreamProxy = modelStreamProxy;
    }

    @Autowired(required = false)
    public void setPromptRegistry(ControlPromptRegistryService promptRegistry) {
        this.promptRegistry = promptRegistry;
    }

    @Autowired(required = false)
    public void setProjectStore(ControlProjectStoreService projectStore) {
        this.projectStore = projectStore;
    }

    @Autowired private com.enterprise.ai.control.client.model.ControlModelCatalogClient catalog;
    @Autowired private ProjectMediaFiles mediaFiles;

    @PostMapping(value="/model/capabilities",consumes=MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResult<JsonNode>> capabilities(HttpServletRequest request,@PathVariable String projectCode) throws IOException {
        byte[] bytes=readBody(request,4096);
        var project=verify(request,projectCode,bytes);
        var body=parse(bytes,Set.of("alias"));
        String filter=body.has("alias") ? alias(body) : null;
        var allowed=grants.require(project).directModels();
        if (filter!=null && !allowed.containsKey(filter)) throw ProjectResourceGrants.denied();
        var result=json.createArrayNode();
        if (allowed.isEmpty()) return success(result);
        var response=catalog.list(null,null,null);
        if (response==null || !response.getStatusCode().is2xxSuccessful() || response.getBody()==null || !(response.getBody().get("data") instanceof List<?> items)) throw upstream();
        for (Object item:items) {
            if (!(item instanceof Map<?,?> model) || !model.containsKey("projectCode") || !"ACTIVE".equals(model.get("status"))
                    || (model.get("projectCode")!=null && !projectCode.equals(model.get("projectCode")))) continue;
            allowed.forEach((name,id)->{
                if (id.equals(model.get("id")) && (filter==null || name.equals(filter))) {
                    var row=result.addObject().put("alias",name).put("modelType",String.valueOf(model.get("modelType")));
                    row.set("capabilities",json.valueToTree(model.get("capabilities")));
                    row.set("tests",json.valueToTree(model.get("capabilityTests")));
                    for (String field : List.of("capabilityMode","capabilitySources","capabilityLimits","capabilityTestTimes")) {
                        if (model.get(field) != null) row.set(field, json.valueToTree(model.get(field)));
                    }
                }
            });
        }
        return success(result);
    }

    @PostMapping(value="/model/files",consumes=MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResult<JsonNode>> uploadMedia(HttpServletRequest request,@PathVariable String projectCode) throws IOException {
        byte[] bytes=readBody(request,11_200_000);
        var project=verify(request,projectCode,bytes);
        var input=parse(bytes,Set.of("alias","data","mimeType"));
        String alias=alias(input);
        String id=grants.requireDirectModel(project,alias);
        record(project,"MODEL_FILE",alias);
        String file=mediaFiles.store(project.projectId(),id,text(input,"mimeType",64),text(input,"data",11_184_812));
        return success(json.createObjectNode().put("fileRef",file).put("expiresIn",900));
    }

    private void expandImages(JsonNode input,Long project,String instance) throws IOException {
        int total=0;
        for (JsonNode msg:input.path("messages")) {
            if (!(msg.get("imageUrls") instanceof com.fasterxml.jackson.databind.node.ArrayNode images)) continue;
            if (images.size()>8) throw invalid();
            for (int i=0;i<images.size();i++) {
                String value=images.get(i).asText("");
                if (value.startsWith("reachai-media://")) {
                    var file=mediaFiles.load(project,instance,value);
                    if (!file.mimeType().startsWith("image/")) throw invalid();
                    total+=file.data().length();
                    if (total>20_000_000) throw invalid();
                    images.set(i,json.getNodeFactory().textNode("data:"+file.mimeType()+";base64,"+file.data()));
                } else if (value.length()>160_000) throw invalid();
            }
        }
    }

    @PostMapping(value="/model/media",consumes=MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResult<JsonNode>> media(HttpServletRequest request,@PathVariable String projectCode) throws IOException {
        byte[] bytes=readBody(request,11_200_000);
        var project=verify(request,projectCode,bytes);
        var input=(ObjectNode)parse(bytes,Set.of("alias","operation","fileRef","data","mimeType","text","language","voice","speed","format","fallbackAliases"));
        String alias=alias(input);
        String id=grants.requireDirectModel(project,alias);
        String operation=text(input,"operation",8);
        if (!Set.of("OCR","ASR","TTS").contains(operation)) throw invalid();
        var fallbacks=resolveFallbackInstances(project,input);
        if (input.has("fileRef")) {
            if (input.has("data") || input.has("mimeType")) throw invalid();
            var file=mediaFiles.load(project.projectId(),id,text(input,"fileRef",128));
            input.put("data",file.data()).put("mimeType",file.mimeType());
        }
        input.remove(List.of("alias","operation","fileRef","fallbackAliases"));
        record(project,"MODEL_"+operation,alias);
        var result=invokeOwner(()->models.mediaForProject(Map.of("projectCode",projectCode,"modelInstanceId",id,
                "modelAlias",alias,"operation",operation,"input",input,"fallbackModelInstanceIds",fallbacks==null?List.of():fallbacks)));
        if (result==null || result.getCode()!=200 || result.getData()==null) throw upstream();
        return success(result.getData());
    }

    @PostMapping(value = "/model/generate", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResult<JsonNode>> generate(HttpServletRequest request,
                                                       @PathVariable String projectCode) throws IOException {
        byte[] body = readBody(request, DEFAULT_BODY_LIMIT);
        var identity = verify(request, projectCode, body);
        var input = parse(body, Set.of("alias", "prompt", "format"));
        String alias = alias(input);
        String instance = grants.requireDirectModel(identity, alias);
        String prompt = text(input, "prompt", 16_000);
        String format = text(input, "format", 8);
        if (!Set.of("text", "json").contains(format)) throw invalid();
        record(identity, "MODEL", alias);
        var result = invokeOwner(() -> models.generateForProject(new ControlModelChatClient.ProjectGeneration(
                projectCode, instance, prompt, format, alias)));
        if (result == null || result.getCode() != 200 || result.getData() == null
                || result.getData().content() == null || result.getData().content().isBlank()) throw upstream();
        if (format.equals("text")) return success(json.getNodeFactory().textNode(result.getData().content()));
        try {
            JsonNode value = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(result.getData().content());
            if (value == null || !value.isObject()) throw upstream();
            return success(value);
        } catch (IOException invalidOutput) {
            throw upstream();
        }
    }

    @PostMapping(value = "/model/chat", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResult<JsonNode>> chat(HttpServletRequest request,
                                                    @PathVariable String projectCode) throws IOException {
        byte[] body = readBody(request, CHAT_BODY_LIMIT);
        var identity = verify(request, projectCode, body);
        JsonNode input = parse(body, ALLOWED_CHAT_FIELDS);
        String alias = alias(input);
        String instance = grants.requireDirectModel(identity, alias);
        List<String> fallbackInstances = resolveFallbackInstances(identity, input);
        expandImages(input,identity.projectId(),instance);
        ParsedChatSpec spec = parseChatSpec(projectCode, instance, fallbackInstances, input);
        record(identity, "MODEL_CHAT", alias);

        List<ControlModelChatClient.ProjectChatMessage> conversation = new ArrayList<>(spec.request().messages());
        int promptTokens = 0;
        int completionTokens = 0;
        int totalTokens = 0;
        Integer reasoningTokens = null;
        int repairAttempts = 0;
        ControlModelChatClient.ProjectChatResponse lastData = null;
        JsonNode structuredOutput = null;

        for (int attempt = 0; attempt <= spec.schemaRepairRetries(); attempt++) {
            ControlModelChatClient.ProjectChatRequest attemptReq = new ControlModelChatClient.ProjectChatRequest(
                    projectCode,
                    instance,
                    List.copyOf(conversation),
                    spec.request().tools(),
                    spec.request().toolChoice(),
                    spec.request().maxTokens(),
                    spec.request().options(),
                    spec.request().fallbackModelInstanceIds(),alias,spec.request().requestId());
            ApiResult<ControlModelChatClient.ProjectChatResponse> res = invokeOwner(() -> models.chatForProject(attemptReq));
            if (res == null || res.getCode() != 200 || res.getData() == null) {
                throw upstream();
            }
            lastData = res.getData();
            if (lastData.usage() != null) {
                promptTokens += lastData.usage().promptTokens();
                completionTokens += lastData.usage().completionTokens();
                totalTokens += lastData.usage().totalTokens();
                if (lastData.usage().reasoningTokens() != null) {
                    reasoningTokens = (reasoningTokens == null ? 0 : reasoningTokens) + lastData.usage().reasoningTokens();
                }
            }
            if (!spec.expectsStructuredJson() || (lastData.toolCalls() != null && !lastData.toolCalls().isEmpty())) {
                break;
            }
            try {
                structuredOutput = ProjectModelSchemaValidator.extractAndValidateJson(
                        lastData.content(), spec.jsonSchema(), spec.strictJsonSchema(), json);
                break;
            } catch (IllegalArgumentException validationError) {
                if (attempt >= spec.schemaRepairRetries()) {
                    throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                            "structured output validation failed: " + validationError.getMessage(), validationError);
                }
                repairAttempts++;
                conversation.add(ControlModelChatClient.ProjectChatMessage.of(
                        "assistant", lastData.content() == null ? "" : lastData.content()));
                conversation.add(ControlModelChatClient.ProjectChatMessage.of(
                        "user",
                        "Your previous output failed JSON Schema validation (" + validationError.getMessage()
                                + "). Return ONLY the corrected JSON matching the schema without markdown fences."));
            }
        }

        if (lastData == null) {
            throw upstream();
        }
        ObjectNode out = json.createObjectNode();
        out.put("content", structuredOutput != null ? structuredOutput.toString()
                : (lastData.content() == null ? "" : lastData.content()));
        if (structuredOutput != null) {
            out.set("structuredOutput", structuredOutput);
        }
        if (lastData.model() != null) out.put("model", lastData.model());
        if (lastData.provider() != null) out.put("provider", lastData.provider());
        if (lastData.reasoningContent() != null) out.put("reasoningContent", lastData.reasoningContent());
        if (lastData.toolCalls() != null && !lastData.toolCalls().isNull()) out.set("toolCalls", lastData.toolCalls());
        if (lastData.finishReason() != null) out.put("finishReason", lastData.finishReason());
        if (lastData.usage() != null || totalTokens > 0) {
            ObjectNode usageNode = out.putObject("usage");
            usageNode.put("promptTokens", promptTokens);
            usageNode.put("completionTokens", completionTokens);
            usageNode.put("totalTokens", totalTokens > 0 ? totalTokens : promptTokens + completionTokens);
            if (reasoningTokens != null) {
                usageNode.put("reasoningTokens", reasoningTokens);
            }
        }
        if (spec.expectsStructuredJson()) {
            out.put("schemaRepairAttempts", repairAttempts);
        }
        return success(out);
    }

    @PostMapping(value = "/model/chat/stream", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<StreamingResponseBody> chatStream(HttpServletRequest request,
                                                            @PathVariable String projectCode) throws IOException {
        byte[] body = readBody(request, CHAT_BODY_LIMIT);
        var identity = verify(request, projectCode, body);
        JsonNode input = parse(body, ALLOWED_CHAT_FIELDS);
        String alias = alias(input);
        String instance = grants.requireDirectModel(identity, alias);
        List<String> fallbackInstances = resolveFallbackInstances(identity, input);
        expandImages(input,identity.projectId(),instance);
        ParsedChatSpec spec = parseChatSpec(projectCode, instance, fallbackInstances, input);
        ControlProjectModelStreamProxy proxy = this.modelStreamProxy;
        if (proxy == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "model stream proxy is unavailable");
        }
        record(identity, "MODEL_CHAT_STREAM", alias);
        StreamingResponseBody stream = outputStream -> proxy.streamProjectChat(spec.request(), outputStream);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header("X-Accel-Buffering", "no")
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .body(stream);
    }

    @PostMapping(value = "/model/embed", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResult<JsonNode>> embed(HttpServletRequest request,
                                                     @PathVariable String projectCode) throws IOException {
        byte[] body = readBody(request, CHAT_BODY_LIMIT);
        var identity = verify(request, projectCode, body);
        JsonNode input = parse(body, Set.of("alias", "fallbackAliases", "texts"));
        String alias = alias(input);
        String instance = grants.requireDirectModel(identity, alias);
        List<String> fallbackInstances = resolveFallbackInstances(identity, input);
        JsonNode textsNode = input.path("texts");
        if (!textsNode.isArray() || textsNode.isEmpty() || textsNode.size() > 64) {
            throw invalid();
        }
        List<String> texts = new ArrayList<>(textsNode.size());
        int totalChars = 0;
        for (JsonNode item : textsNode) {
            if (!item.isTextual() || item.textValue().isBlank() || item.textValue().length() > 8_000) {
                throw invalid();
            }
            totalChars += item.textValue().length();
            if (totalChars > 64_000) {
                throw invalid();
            }
            texts.add(item.textValue());
        }
        record(identity, "MODEL_EMBED", alias);
        ApiResult<ControlModelChatClient.ProjectEmbeddingResponse> res = invokeOwner(() ->
                models.embedForProject(new ControlModelChatClient.ProjectEmbeddingRequest(
                        projectCode, instance, texts, fallbackInstances,alias,null)));
        if (res == null || res.getCode() != 200 || res.getData() == null || res.getData().embeddings() == null) {
            throw upstream();
        }
        return success(json.valueToTree(res.getData()));
    }

    @PostMapping(value = "/model/rerank", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResult<JsonNode>> rerank(HttpServletRequest request,
                                                      @PathVariable String projectCode) throws IOException {
        byte[] body = readBody(request, CHAT_BODY_LIMIT);
        var identity = verify(request, projectCode, body);
        JsonNode input = parse(body, Set.of("alias", "fallbackAliases", "query", "documents", "topN"));
        String alias = alias(input);
        String instance = grants.requireDirectModel(identity, alias);
        List<String> fallbackInstances = resolveFallbackInstances(identity, input);
        String query = text(input, "query", 4_000);
        JsonNode docsNode = input.path("documents");
        if (!docsNode.isArray() || docsNode.isEmpty() || docsNode.size() > 100) {
            throw invalid();
        }
        List<String> documents = new ArrayList<>(docsNode.size());
        for (JsonNode doc : docsNode) {
            if (!doc.isTextual() || doc.textValue().isBlank() || doc.textValue().length() > 8_000) {
                throw invalid();
            }
            documents.add(doc.textValue());
        }
        Integer topN = null;
        if (input.has("topN") && !input.get("topN").isNull()) {
            if (!input.get("topN").isInt() || input.get("topN").intValue() < 1 || input.get("topN").intValue() > 100) {
                throw invalid();
            }
            topN = input.get("topN").intValue();
        }
        record(identity, "MODEL_RERANK", alias);
        Integer effectiveTopN = topN;
        ApiResult<ControlModelChatClient.ProjectRerankResponse> res = invokeOwner(() ->
                models.rerankForProject(new ControlModelChatClient.ProjectRerankRequest(
                        projectCode, instance, query, documents, effectiveTopN, fallbackInstances,alias,null)));
        if (res == null || res.getCode() != 200 || res.getData() == null || res.getData().results() == null) {
            throw upstream();
        }
        return success(json.valueToTree(res.getData()));
    }

    @PostMapping(value = "/knowledge/search", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResult<JsonNode>> search(HttpServletRequest request, @PathVariable String projectCode)
            throws IOException {
        byte[] body = readBody(request, DEFAULT_BODY_LIMIT);
        var identity = verify(request, projectCode, body);
        var input = parse(body, Set.of("alias", "query", "topK", "queries", "contextWindowChunks"));
        String alias = alias(input);
        var project = grants.require(identity);
        Long baseId = project.directKnowledge().get(alias);
        if (baseId == null || baseId <= 0) throw ProjectResourceGrants.denied();
        String query = text(input, "query", 2_000);
        JsonNode topK = input.path("topK");
        if (!topK.isInt() || topK.intValue() < 1 || topK.intValue() > 20) throw invalid();
        List<String> extraQueries = null;
        if (input.hasNonNull("queries")) {
            JsonNode qNode = input.get("queries");
            if (!qNode.isArray() || qNode.size() > 4) throw invalid();
            extraQueries = new ArrayList<>(qNode.size());
            for (JsonNode item : qNode) {
                if (!item.isTextual() || item.textValue().isBlank() || item.textValue().length() > 2_000) {
                    throw invalid();
                }
                extraQueries.add(item.textValue().trim());
            }
        }
        Integer contextWindowChunks = null;
        if (input.hasNonNull("contextWindowChunks")) {
            JsonNode wNode = input.get("contextWindowChunks");
            if (!wNode.isInt() || wNode.intValue() < 0 || wNode.intValue() > 3) throw invalid();
            contextWindowChunks = wNode.intValue();
        }
        record(identity, "KNOWLEDGE", alias);
        var ownerRequest = new LinkedHashMap<String, Object>();
        ownerRequest.put("baseId", baseId);
        ownerRequest.put("query", query);
        ownerRequest.put("topK", topK.intValue());
        if (project.getWorkspaceId() != null) ownerRequest.put("workspaceId", project.getWorkspaceId());
        if (extraQueries != null && !extraQueries.isEmpty()) ownerRequest.put("queries", extraQueries);
        if (contextWindowChunks != null) ownerRequest.put("contextWindowChunks", contextWindowChunks);
        var result = knowledge.searchProjectEvidence(identity, json.writeValueAsBytes(ownerRequest));
        if (result.status() == 403) throw ProjectResourceGrants.denied();
        if (result.status() != 200 || result.body() == null) throw upstream();
        // Global error advice may wrap an owner exception in a successful HTTP status.
        var data = json.readTree(result.body());
        if (data == null || !data.isArray()) throw upstream();
        return success(data);
    }

    @PostMapping(value = "/prompts/get", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResult<JsonNode>> getPrompt(HttpServletRequest request,
                                                         @PathVariable String projectCode) throws IOException {
        byte[] body = readBody(request, DEFAULT_BODY_LIMIT);
        var identity = verify(request, projectCode, body);
        JsonNode input = parse(body, Set.of("promptKey", "version", "label"));
        ControlPromptRegistryService registry = requirePromptRegistry();
        String promptKey = text(input, "promptKey", 96);
        Integer version = optionalPositiveInt(input, "version");
        String label = optionalText(input, "label", 32);
        record(identity, "PROMPT_GET", promptKey);
        var view = registry.getPrompt(projectCode, promptKey, version, label);
        return success(json.valueToTree(view));
    }

    @PostMapping(value = "/prompts/render", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResult<JsonNode>> renderPrompt(HttpServletRequest request,
                                                            @PathVariable String projectCode) throws IOException {
        byte[] body = readBody(request, CHAT_BODY_LIMIT);
        var identity = verify(request, projectCode, body);
        JsonNode input = parse(body, Set.of("promptKey", "version", "label", "variables"));
        ControlPromptRegistryService registry = requirePromptRegistry();
        String promptKey = text(input, "promptKey", 96);
        Integer version = optionalPositiveInt(input, "version");
        String label = optionalText(input, "label", 32);
        Map<String, Object> variables = Map.of();
        if (input.hasNonNull("variables")) {
            if (!input.get("variables").isObject()) {
                throw invalid();
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> converted = json.convertValue(input.get("variables"), Map.class);
            variables = converted == null ? Map.of() : converted;
        }
        record(identity, "PROMPT_RENDER", promptKey);
        var rendered = registry.renderPrompt(projectCode, promptKey, version, label, variables);
        return success(json.valueToTree(rendered));
    }

    @PostMapping(value = "/store/put", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResult<JsonNode>> storePut(HttpServletRequest request,
                                                        @PathVariable String projectCode) throws IOException {
        byte[] body = readBody(request, CHAT_BODY_LIMIT);
        var identity = verify(request, projectCode, body);
        JsonNode input = parse(body, Set.of("namespace", "key", "value", "indexText", "embeddingAlias", "ttlSeconds"));
        ControlProjectStoreService store = requireProjectStore(identity, projectCode);
        Object rawNamespace = extractNamespaceValue(input, "namespace", true);
        String key = text(input, "key", 128);
        JsonNode valueNode = input.path("value");
        if (!valueNode.isObject()) {
            throw invalid();
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> valueMap = json.convertValue(valueNode, Map.class);
        String indexText = optionalText(input, "indexText", 16_000);
        Integer ttlSeconds = optionalPositiveInt(input, "ttlSeconds");
        List<Float> embedding = null;
        String embeddingModel = null;
        if (input.hasNonNull("embeddingAlias")) {
            String embAlias = validateModelAliasField(input, "embeddingAlias");
            String embInstance = grants.requireDirectModel(identity, embAlias);
            String textToEmbed = (indexText != null && !indexText.isBlank())
                    ? indexText : valueNode.toString();
            if (textToEmbed.length() > 8_000) {
                textToEmbed = textToEmbed.substring(0, 8_000);
            }
            if (!textToEmbed.isBlank()) {
                String finalText = textToEmbed;
                ApiResult<ControlModelChatClient.ProjectEmbeddingResponse> embRes = invokeOwner(() ->
                        models.embedForProject(new ControlModelChatClient.ProjectEmbeddingRequest(
                                projectCode, embInstance, List.of(finalText), null, embAlias, null)));
                if (embRes == null || embRes.getCode() != 200 || embRes.getData() == null
                        || embRes.getData().embeddings() == null || embRes.getData().embeddings().isEmpty()) {
                    throw upstream();
                }
                embedding = embRes.getData().embeddings().get(0);
                embeddingModel = embRes.getData().model() != null ? embRes.getData().model() : embAlias;
            }
        }
        record(identity, "STORE_PUT", key);
        var saved = store.putItem(new ControlProjectStoreService.PutStoreItemCommand(
                identity.projectId(),
                identity.projectCode(),
                rawNamespace,
                key,
                valueMap == null ? Map.of() : valueMap,
                indexText,
                embedding,
                embeddingModel,
                ttlSeconds),
                "project:" + projectCode);
        return success(json.valueToTree(saved));
    }

    @PostMapping(value = "/store/get", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResult<JsonNode>> storeGet(HttpServletRequest request,
                                                        @PathVariable String projectCode) throws IOException {
        byte[] body = readBody(request, DEFAULT_BODY_LIMIT);
        var identity = verify(request, projectCode, body);
        JsonNode input = parse(body, Set.of("namespace", "key"));
        ControlProjectStoreService store = requireProjectStore(identity, projectCode);
        Object rawNamespace = extractNamespaceValue(input, "namespace", true);
        String key = text(input, "key", 128);
        record(identity, "STORE_GET", key);
        return success(json.valueToTree(store.getItem(identity.projectId(), identity.projectCode(), rawNamespace, key)));
    }

    @PostMapping(value = "/store/delete", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResult<JsonNode>> storeDelete(HttpServletRequest request,
                                                           @PathVariable String projectCode) throws IOException {
        byte[] body = readBody(request, DEFAULT_BODY_LIMIT);
        var identity = verify(request, projectCode, body);
        JsonNode input = parse(body, Set.of("namespace", "key"));
        ControlProjectStoreService store = requireProjectStore(identity, projectCode);
        Object rawNamespace = extractNamespaceValue(input, "namespace", true);
        String key = text(input, "key", 128);
        record(identity, "STORE_DELETE", key);
        return success(json.valueToTree(store.deleteItem(identity.projectId(), identity.projectCode(), rawNamespace, key)));
    }

    @PostMapping(value = "/store/search", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResult<JsonNode>> storeSearch(HttpServletRequest request,
                                                           @PathVariable String projectCode) throws IOException {
        byte[] body = readBody(request, DEFAULT_BODY_LIMIT);
        var identity = verify(request, projectCode, body);
        JsonNode input = parse(body, Set.of("namespacePrefix", "query", "filter", "embeddingAlias", "limit"));
        ControlProjectStoreService store = requireProjectStore(identity, projectCode);
        Object rawPrefix = extractNamespaceValue(input, "namespacePrefix", false);
        String query = optionalText(input, "query", 2_000);
        Map<String, Object> filter = Map.of();
        if (input.hasNonNull("filter")) {
            if (!input.get("filter").isObject()) {
                throw invalid();
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> converted = json.convertValue(input.get("filter"), Map.class);
            filter = converted == null ? Map.of() : converted;
        }
        Integer limit = optionalPositiveInt(input, "limit");
        List<Float> queryEmbedding = null;
        String embAlias = null;
        if (input.hasNonNull("embeddingAlias")) {
            embAlias = validateModelAliasField(input, "embeddingAlias");
            String embInstance = grants.requireDirectModel(identity, embAlias);
            if (query != null && !query.isBlank()) {
                String q = query.trim();
                String queryAlias = embAlias;
                ApiResult<ControlModelChatClient.ProjectEmbeddingResponse> embRes = invokeOwner(() ->
                        models.embedForProject(new ControlModelChatClient.ProjectEmbeddingRequest(
                                projectCode, embInstance, List.of(q), null, queryAlias, null)));
                if (embRes == null || embRes.getCode() != 200 || embRes.getData() == null
                        || embRes.getData().embeddings() == null || embRes.getData().embeddings().isEmpty()) {
                    throw upstream();
                }
                queryEmbedding = embRes.getData().embeddings().get(0);
            }
        }
        record(identity, "STORE_SEARCH", embAlias != null ? embAlias : "lexical");
        var hits = store.searchItems(new ControlProjectStoreService.SearchStoreCommand(
                identity.projectId(), identity.projectCode(), rawPrefix, query, queryEmbedding, filter, limit));
        return success(json.valueToTree(hits));
    }

    @PostMapping(value = "/store/namespaces", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResult<JsonNode>> storeNamespaces(HttpServletRequest request,
                                                               @PathVariable String projectCode) throws IOException {
        byte[] body = readBody(request, DEFAULT_BODY_LIMIT);
        var identity = verify(request, projectCode, body);
        JsonNode input = parse(body, Set.of("prefix", "maxDepth", "limit"));
        ControlProjectStoreService store = requireProjectStore(identity, projectCode);
        Object rawPrefix = extractNamespaceValue(input, "prefix", false);
        Integer maxDepth = optionalPositiveInt(input, "maxDepth");
        Integer limit = optionalPositiveInt(input, "limit");
        record(identity, "STORE_NAMESPACES", "list");
        return success(json.valueToTree(store.listNamespaces(identity.projectId(), identity.projectCode(), rawPrefix, maxDepth, limit)));
    }

    private ControlProjectStoreService requireProjectStore(
            CapabilityProjectRequestVerificationGateway.VerifiedProject identity, String projectCode) {
        if (identity == null || identity.projectId() == null || identity.projectId() <= 0
                || !projectCode.equals(identity.projectCode())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "verified store project is required");
        }
        ControlProjectStoreService s = this.projectStore;
        if (s == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "project entity store is unavailable");
        }
        return s;
    }

    private static Object extractNamespaceValue(JsonNode input, String field, boolean required) {
        if (!input.hasNonNull(field)) {
            if (required) throw invalid();
            return null;
        }
        JsonNode node = input.get(field);
        if (node.isTextual()) {
            return node.textValue();
        }
        if (node.isArray()) {
            List<String> parts = new ArrayList<>(node.size());
            for (JsonNode elem : node) {
                if (!elem.isTextual()) throw invalid();
                parts.add(elem.textValue());
            }
            return parts;
        }
        throw invalid();
    }

    private static String validateModelAliasField(JsonNode input, String field) {
        String alias = text(input, field, 64);
        if (!alias.matches("[a-z][a-z0-9_-]{0,63}")) throw invalid();
        return alias;
    }

    private ControlPromptRegistryService requirePromptRegistry() {
        ControlPromptRegistryService reg = this.promptRegistry;
        if (reg == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "prompt registry is unavailable");
        }
        return reg;
    }

    private static Integer optionalPositiveInt(JsonNode input, String field) {
        if (!input.hasNonNull(field)) return null;
        JsonNode n = input.get(field);
        if (!n.isInt() || n.intValue() <= 0) throw invalid();
        return n.intValue();
    }

    private List<String> resolveFallbackInstances(CapabilityProjectRequestVerificationGateway.VerifiedProject identity,
                                                  JsonNode input) {
        if (!input.hasNonNull("fallbackAliases")) {
            return null;
        }
        JsonNode node = input.get("fallbackAliases");
        if (!node.isArray() || node.size() > 3) {
            throw invalid();
        }
        if (node.isEmpty()) {
            return null;
        }
        List<String> instances = new ArrayList<>(node.size());
        for (JsonNode item : node) {
            if (!item.isTextual() || !item.textValue().matches("[a-z][a-z0-9_-]{0,63}")) {
                throw invalid();
            }
            instances.add(grants.requireDirectModel(identity, item.textValue()));
        }
        return List.copyOf(instances);
    }

    private ParsedChatSpec parseChatSpec(String projectCode,
                                         String instanceId,
                                         List<String> fallbackInstances,
                                         JsonNode input) {
        List<ControlModelChatClient.ProjectChatMessage> messages = new ArrayList<>();
        if (input.hasNonNull("systemPrompt")) {
            messages.add(ControlModelChatClient.ProjectChatMessage.of("system", text(input, "systemPrompt", 16_000)));
        }
        if (input.has("messages") && !input.get("messages").isNull()) {
            JsonNode rawMessages = input.get("messages");
            if (!rawMessages.isArray() || rawMessages.isEmpty() || rawMessages.size() > 64) {
                throw invalid();
            }
            for (JsonNode msg : rawMessages) {
                if (!msg.isObject()) throw invalid();
                var fieldNames = msg.fieldNames();
                while (fieldNames.hasNext()) {
                    if (!ALLOWED_MESSAGE_FIELDS.contains(fieldNames.next())) throw invalid();
                }
                String role = text(msg, "role", 16);
                if (!ALLOWED_ROLES.contains(role)) throw invalid();
                String content = optionalText(msg, "content", 32_000);
                String reasoning = optionalText(msg, "reasoningContent", 32_000);
                JsonNode toolCalls = msg.hasNonNull("toolCalls") ? msg.get("toolCalls") : null;
                if (toolCalls != null && !toolCalls.isArray()) throw invalid();
                String toolCallId = optionalText(msg, "toolCallId", 128);
                String name = optionalText(msg, "name", 128);
                List<String> imageUrls = null;
                if (msg.hasNonNull("imageUrls")) {
                    JsonNode imgNode = msg.get("imageUrls");
                    if (!imgNode.isArray() || imgNode.size() > 8) throw invalid();
                    imageUrls = new ArrayList<>(imgNode.size());
                    for (JsonNode img : imgNode) {
                        if (!img.isTextual() || img.textValue().isBlank() || img.textValue().length() > 11_185_000) {
                            throw invalid();
                        }
                        imageUrls.add(img.textValue());
                    }
                }
                if ((content == null || content.isBlank()) && toolCalls == null && (imageUrls == null || imageUrls.isEmpty())) {
                    throw invalid();
                }
                messages.add(new ControlModelChatClient.ProjectChatMessage(
                        role, content, reasoning, toolCalls, toolCallId, name, imageUrls));
            }
        }
        if (input.hasNonNull("prompt")) {
            messages.add(ControlModelChatClient.ProjectChatMessage.of("user", text(input, "prompt", 32_000)));
        }
        if (messages.isEmpty() || messages.size() > 64) {
            throw invalid();
        }

        Map<String, Object> options = new LinkedHashMap<>();
        if (input.hasNonNull("temperature")) {
            if (!input.get("temperature").isNumber()) throw invalid();
            double temp = input.get("temperature").doubleValue();
            if (temp < 0.0 || temp > 2.0) throw invalid();
            options.put("temperature", temp);
        }
        if (input.hasNonNull("topP")) {
            if (!input.get("topP").isNumber()) throw invalid();
            double topP = input.get("topP").doubleValue();
            if (topP <= 0.0 || topP > 1.0) throw invalid();
            options.put("top_p", topP);
        }
        if (input.hasNonNull("seed")) {
            if (!input.get("seed").isIntegralNumber()) throw invalid();
            options.put("seed", input.get("seed").longValue());
        }
        if (input.hasNonNull("stop")) {
            JsonNode stop = input.get("stop");
            if (stop.isTextual()) {
                options.put("stop", List.of(stop.textValue()));
            } else if (stop.isArray() && stop.size() <= 4) {
                List<String> stops = new ArrayList<>(stop.size());
                for (JsonNode s : stop) {
                    if (!s.isTextual() || s.textValue().length() > 128) throw invalid();
                    stops.add(s.textValue());
                }
                options.put("stop", stops);
            } else {
                throw invalid();
            }
        }
        Integer maxTokens = null;
        if (input.hasNonNull("maxTokens")) {
            if (!input.get("maxTokens").isInt() || input.get("maxTokens").intValue() < 1
                    || input.get("maxTokens").intValue() > 8192) {
                throw invalid();
            }
            maxTokens = input.get("maxTokens").intValue();
        }
        JsonNode tools = input.hasNonNull("tools") ? input.get("tools") : null;
        if (tools != null && (!tools.isArray() || tools.size() > 64)) {
            throw invalid();
        }
        JsonNode toolChoice = input.hasNonNull("toolChoice") ? input.get("toolChoice") : null;

        String responseFormat = optionalText(input, "responseFormat", 24);
        if (responseFormat != null && !Set.of("text", "json_object", "json_schema").contains(responseFormat)) {
            throw invalid();
        }
        JsonNode jsonSchema = input.hasNonNull("jsonSchema") ? input.get("jsonSchema") : null;
        if (jsonSchema != null && !jsonSchema.isObject()) {
            throw invalid();
        }
        if ("json_schema".equals(responseFormat) && jsonSchema == null) {
            throw invalid();
        }
        boolean strictJsonSchema = !input.hasNonNull("strictJsonSchema") || input.get("strictJsonSchema").asBoolean(true);
        boolean expectsStructuredJson = jsonSchema != null
                || "json_object".equals(responseFormat);
        Map<String, Object> rfOption = ProjectModelSchemaValidator.buildResponseFormatOption(
                responseFormat, jsonSchema, strictJsonSchema, json);
        if (rfOption != null) {
            options.put("response_format", rfOption);
        }
        if (jsonSchema != null) {
            messages.add(0, ControlModelChatClient.ProjectChatMessage.of(
                    "system", ProjectModelSchemaValidator.buildSchemaSystemDirective(jsonSchema, json)));
        }

        int schemaRepairRetries = jsonSchema != null ? 1 : 0;
        if (input.hasNonNull("schemaRepairRetries")) {
            if (!input.get("schemaRepairRetries").isInt()
                    || input.get("schemaRepairRetries").intValue() < 0
                    || input.get("schemaRepairRetries").intValue() > 2) {
                throw invalid();
            }
            schemaRepairRetries = input.get("schemaRepairRetries").intValue();
        }

        return new ParsedChatSpec(
                new ControlModelChatClient.ProjectChatRequest(
                        projectCode, instanceId, messages, tools, toolChoice, maxTokens, options, fallbackInstances,alias(input),java.util.UUID.randomUUID().toString()),
                expectsStructuredJson,
                jsonSchema,
                strictJsonSchema,
                schemaRepairRetries);
    }

    private <T> ApiResult<T> invokeOwner(java.util.function.Supplier<ApiResult<T>> call) {
        try {
            ApiResult<T> res = call.get();
            if (res != null && res.getCode() == 403) {
                throw ProjectResourceGrants.denied();
            }
            if (res != null && res.getCode() == 429) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
            if (res != null && res.getCode() == 400) {
                throw invalid();
            }
            return res;
        } catch (FeignException.TooManyRequests limited) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"project model quota reached");
        } catch (FeignException.Forbidden forbidden) {
            throw ProjectResourceGrants.denied();
        } catch (FeignException.BadRequest badRequest) {
            throw invalid();
        } catch (FeignException upstreamError) {
            throw upstream();
        }
    }

    private record ParsedChatSpec(
            ControlModelChatClient.ProjectChatRequest request,
            boolean expectsStructuredJson,
            JsonNode jsonSchema,
            boolean strictJsonSchema,
            int schemaRepairRetries) {
    }

    private static ResponseEntity<ApiResult<JsonNode>> success(JsonNode data) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResult.ok(data));
    }

    private static byte[] readBody(HttpServletRequest request, int limit) throws IOException {
        if (request.getContentLengthLong() > limit) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
        byte[] body = request.getInputStream().readNBytes(limit + 1);
        if (body.length > limit) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
        return body;
    }

    private CapabilityProjectRequestVerificationGateway.VerifiedProject verify(HttpServletRequest request,
                                                                               String project, byte[] body) {
        String digest = InternalServiceHmac.bodySha256Hex(body);
        if (request.getQueryString() != null || !project.matches("[a-z0-9][a-z0-9_-]{0,95}")
                || !InternalServiceHmac.digestEqualsConstantTime(digest,
                        request.getHeader(ProjectRequestAuthHeaders.BODY_SHA256))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "project signature is invalid");
        }
        return credentials.verify(new CapabilityProjectRequestVerificationGateway.ProjectRequest(
                project, request.getHeader(ProjectRequestAuthHeaders.APP_KEY), "POST", request.getRequestURI(),
                request.getHeader(ProjectRequestAuthHeaders.TIMESTAMP), request.getHeader(ProjectRequestAuthHeaders.NONCE),
                digest, request.getHeader(ProjectRequestAuthHeaders.SIGNATURE)));
    }

    private JsonNode parse(byte[] body, Set<String> allowed) {
        try {
            JsonNode node = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(body);
            if (node == null || !node.isObject()) throw invalid();
            var names = node.fieldNames();
            while (names.hasNext()) if (!allowed.contains(names.next())) throw invalid();
            return node;
        } catch (IOException malformed) {
            throw invalid();
        }
    }

    private static String text(JsonNode input, String field, int limit) {
        var value = input.path(field);
        if (!value.isTextual() || value.textValue().isBlank() || value.textValue().length() > limit) throw invalid();
        return value.textValue();
    }

    private static String optionalText(JsonNode input, String field, int limit) {
        if (!input.hasNonNull(field)) return null;
        var value = input.get(field);
        if (!value.isTextual() || value.textValue().length() > limit) throw invalid();
        return value.textValue();
    }

    private static String alias(JsonNode input) {
        String alias = text(input, "alias", 64);
        if (!alias.matches("[a-z][a-z0-9_-]{0,63}")) throw invalid();
        return alias;
    }

    private void record(CapabilityProjectRequestVerificationGateway.VerifiedProject identity, String kind, String alias) {
        audit.record(null, "PROJECT_RESOURCE_REQUESTED", kind, alias, Map.of("projectCode", identity.projectCode(),
                "projectId", identity.projectId(), "credentialId", identity.credentialId()));
    }

    private static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "invalid resource request");
    }

    private static ResponseStatusException upstream() {
        return new ResponseStatusException(HttpStatus.BAD_GATEWAY, "resource returned an invalid result");
    }
}
