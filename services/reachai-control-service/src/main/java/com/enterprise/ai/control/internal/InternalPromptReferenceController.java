package com.enterprise.ai.control.internal;

import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.enterprise.ai.control.identity.ResourceAccessService;
import com.enterprise.ai.control.internalauth.ControlInternalServiceAuthVerifier;
import com.enterprise.ai.control.prompt.ControlPromptRegistryService;
import com.enterprise.ai.control.prompt.ControlPromptRegistryService.PromptVersionView;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/** Signed Runtime requests resolve static snippets by project scope or by registered app and template ID. */
@RestController
@RequiredArgsConstructor
@Slf4j
@RequestMapping("/internal/control/prompts")
public class InternalPromptReferenceController {

    static final int MAX_REFERENCES = 64;
    static final int MAX_SNIPPET_CHARS = 32_768;
    static final int MAX_TOTAL_CHARS = 131_072;

    private static final String PRODUCTION_LABEL = "production";
    private static final Pattern PROJECT_CODE_PATTERN = Pattern.compile("[a-z0-9][a-z0-9_-]{0,95}");
    private static final Pattern PROMPT_KEY_PATTERN = Pattern.compile("[a-z][a-z0-9_.-]{1,95}");

    private final ControlInternalServiceAuthVerifier authVerifier;
    private final CapabilityProjectOnboardingClient capabilityProjectClient;
    private final ControlPromptRegistryService promptRegistryService;
    private final ObjectMapper objectMapper;
    private ResourceAccessService resources;

    @Autowired
    void setResources(ResourceAccessService resources) {
        this.resources = resources;
    }

    @PostMapping(value = "/resolve", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<List<ResolvedPromptSnippet>> resolve(
            HttpServletRequest request,
            @RequestBody(required = false) byte[] exactBody) {
        byte[] rawBody = exactBody == null ? new byte[0] : exactBody;
        authVerifier.requireRuntime(request, rawBody);

        ParsedResolveRequest parsed = parseAndValidateRequest(rawBody);
        String projectCode = parsed.projectId() == null ? null : resolveProjectCode(parsed.projectId());

        List<ResolvedPromptSnippet> resolved = new ArrayList<>(parsed.references().size());
        long totalChars = 0L;
        for (PromptReference reference : parsed.references()) {
            if (reference.templateId() != null && (resources == null || !resources.allowsUse(
                    parsed.appKind(), parsed.appId(), "PROMPT", reference.templateId().toString()))) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Prompt use denied");
            }
            PromptVersionView view = fetchPrompt(projectCode, reference);
            verifyPromptOwnershipAndVersion(projectCode, reference, view);
            String snippet = extractAndValidateStaticSnippet(view);
            totalChars += snippet.length();
            if (totalChars > MAX_TOTAL_CHARS) {
                throw badRequest("Resolved prompt content exceeds total character limit");
            }
            resolved.add(new ResolvedPromptSnippet(reference.key(), view.version(), snippet));
        }

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(List.copyOf(resolved));
    }

    private ParsedResolveRequest parseAndValidateRequest(byte[] rawBody) {
        if (rawBody.length == 0) {
            throw badRequest("Prompt resolution request is invalid");
        }
        JsonNode root;
        try {
            root = objectMapper.reader()
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                    .readTree(new ByteArrayInputStream(rawBody));
        } catch (IOException | RuntimeException ex) {
            throw badRequest("Prompt resolution request is invalid");
        }
        if (root == null || !root.isObject()) {
            throw badRequest("Prompt resolution request is invalid");
        }

        boolean independent = root.has("appKind") || root.has("appId");
        Long projectId = null;
        String kind = null;
        String appId = null;
        if (independent) {
            kind = root.path("appKind").textValue();
            appId = root.path("appId").textValue();
            if (root.size() != 3 || !("AGENT".equals(kind) || "WORKFLOW".equals(kind))
                    || !StringUtils.hasText(appId) || !appId.equals(appId.trim())) {
                throw badRequest("Prompt resolution request is invalid");
            }
        } else {
            JsonNode projectIdNode = root.path("projectId");
            if (root.size() != 2 || !projectIdNode.isIntegralNumber() || !projectIdNode.canConvertToLong()
                    || projectIdNode.longValue() <= 0L) {
                throw badRequest("Prompt resolution request is invalid");
            }
            projectId = projectIdNode.longValue();
        }

        JsonNode referencesNode = root.get("references");
        if (referencesNode == null || !referencesNode.isArray()) {
            throw badRequest("Prompt resolution request is invalid");
        }
        int size = referencesNode.size();
        if (size < 1 || size > MAX_REFERENCES) {
            throw badRequest("Prompt resolution request is invalid");
        }

        List<PromptReference> references = new ArrayList<>(size);
        Set<String> aliases = new HashSet<>();
        for (JsonNode item : referencesNode) {
            PromptReference reference = parseReference(item, independent);
            if (independent && !aliases.add(reference.key())) {
                throw badRequest("Duplicate independent prompt alias");
            }
            references.add(reference);
        }
        return new ParsedResolveRequest(projectId, kind, appId, List.copyOf(references));
    }

    private static PromptReference parseReference(JsonNode item, boolean independent) {
        if (item == null || !item.isObject()) {
            throw badRequest("Prompt resolution request is invalid");
        }
        Iterator<String> itemFields = item.fieldNames();
        while (itemFields.hasNext()) {
            String field = itemFields.next();
            if (!"key".equals(field) && !"version".equals(field)
                    && !(independent && ("templateId".equals(field) || "label".equals(field)))) {
                throw badRequest("Prompt resolution request is invalid");
            }
        }
        JsonNode keyNode = item.get("key");
        if (keyNode == null || !keyNode.isTextual()) {
            throw badRequest("Prompt resolution request is invalid");
        }
        String key = keyNode.textValue();
        if (!StringUtils.hasText(key)
                || !key.equals(key.trim())
                || !PROMPT_KEY_PATTERN.matcher(key).matches()) {
            throw badRequest("Prompt resolution request is invalid");
        }

        Integer version = null;
        JsonNode versionNode = item.get("version");
        if (versionNode != null && !versionNode.isNull()) {
            if (!versionNode.isIntegralNumber() || !versionNode.canConvertToInt()) {
                throw badRequest("Prompt resolution request is invalid");
            }
            int parsedVersion = versionNode.intValue();
            if (parsedVersion <= 0) {
                throw badRequest("Prompt resolution request is invalid");
            }
            version = parsedVersion;
        }
        Long templateId = null;
        if (independent) {
            JsonNode id = item.path("templateId");
            if (!id.isIntegralNumber() || !id.canConvertToLong() || id.longValue() <= 0
                    || (version == null && !PRODUCTION_LABEL.equals(item.path("label").textValue()))
                    || (version != null && item.has("label"))) {
                throw badRequest("Prompt resolution request is invalid");
            }
            templateId = id.longValue();
        }
        return new PromptReference(key, version, templateId);
    }

    private String resolveProjectCode(long projectId) {
        Map<String, Object> project;
        try {
            project = capabilityProjectClient.getProjectById(projectId);
        } catch (FeignException ex) {
            int status = ex.status();
            if (status == HttpStatus.NOT_FOUND.value()) {
                throw notFound("Prompt project not found");
            }
            if (status == HttpStatus.BAD_REQUEST.value() || status == HttpStatus.FORBIDDEN.value()) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Prompt project is not accessible");
            }
            log.warn("Control prompt resolution project lookup failed status={}", status);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Prompt project lookup unavailable");
        } catch (ResponseStatusException ex) {
            int status = ex.getStatusCode().value();
            if (status == HttpStatus.NOT_FOUND.value()) {
                throw notFound("Prompt project not found");
            }
            if (status == HttpStatus.BAD_REQUEST.value() || status == HttpStatus.FORBIDDEN.value()) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Prompt project is not accessible");
            }
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Prompt project lookup unavailable");
        } catch (RuntimeException ex) {
            log.warn("Control prompt resolution project lookup failed error={}", ex.getClass().getSimpleName());
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Prompt project lookup unavailable");
        }

        if (project == null || project.isEmpty()) {
            throw notFound("Prompt project not found");
        }
        verifyReturnedProjectId(project.get("projectId"), projectId);

        Object rawCode = project.get("projectCode");
        if (!(rawCode instanceof String codeText)) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Prompt project lookup unavailable");
        }
        String projectCode = codeText.trim();
        if (!PROJECT_CODE_PATTERN.matcher(projectCode).matches()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Prompt project lookup unavailable");
        }
        return projectCode;
    }

    private static void verifyReturnedProjectId(Object candidate, long expectedProjectId) {
        long actual;
        if (candidate instanceof Integer || candidate instanceof Long
                || candidate instanceof Short || candidate instanceof Byte) {
            actual = ((Number) candidate).longValue();
        } else if (candidate instanceof BigInteger bigInteger) {
            try {
                actual = bigInteger.longValueExact();
            } catch (ArithmeticException ex) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Prompt project lookup unavailable");
            }
        } else {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Prompt project lookup unavailable");
        }
        if (actual != expectedProjectId) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Prompt project mismatch");
        }
    }

    private PromptVersionView fetchPrompt(String projectCode, PromptReference reference) {
        try {
            if (reference.templateId() != null) {
                var result = promptRegistryService.getIndependent(reference.templateId(), reference.version(),
                        reference.version() == null ? PRODUCTION_LABEL : null);
                if (result.templateId() != reference.templateId()) {
                    throw badRequest("Prompt ownership mismatch");
                }
                return result.view();
            }
            if (reference.version() != null) {
                return promptRegistryService.getPrompt(projectCode, reference.key(), reference.version(), null);
            }
            return promptRegistryService.getPrompt(projectCode, reference.key(), null, PRODUCTION_LABEL);
        } catch (ResponseStatusException ex) {
            int status = ex.getStatusCode().value();
            if (status == HttpStatus.NOT_FOUND.value()) {
                throw notFound("Prompt reference not found");
            }
            if (status == HttpStatus.BAD_REQUEST.value()) {
                throw badRequest("Prompt reference is invalid");
            }
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Prompt reference cannot be resolved");
        } catch (RuntimeException ex) {
            log.warn("Control prompt resolution lookup failed error={}", ex.getClass().getSimpleName());
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Prompt registry unavailable");
        }
    }

    private static void verifyPromptOwnershipAndVersion(
            String projectCode,
            PromptReference reference,
            PromptVersionView view) {
        if (view == null) {
            throw notFound("Prompt reference not found");
        }
        if (!Objects.equals(projectCode, view.projectCode())
                || (reference.templateId() == null && !reference.key().equals(view.promptKey()))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Prompt ownership mismatch");
        }
        if (view.version() <= 0) {
            throw badRequest("Prompt version is invalid");
        }
        if (reference.version() != null) {
            if (view.version() != reference.version()) {
                throw badRequest("Prompt version mismatch");
            }
        } else {
            if (!PRODUCTION_LABEL.equals(view.resolvedLabel())) {
                throw notFound("Prompt production label is not assigned");
            }
            if (view.labels() != null && !Objects.equals(view.labels().get(PRODUCTION_LABEL), view.version())) {
                throw notFound("Prompt production label is not assigned");
            }
        }
    }

    private static String extractAndValidateStaticSnippet(PromptVersionView view) {
        if (view.messagesTemplate() != null && !view.messagesTemplate().isEmpty()) {
            throw badRequest("Prompt template is not a static snippet");
        }
        String snippet = StringUtils.hasText(view.systemTemplate())
                ? view.systemTemplate()
                : view.userTemplate();
        if (!StringUtils.hasText(snippet)) {
            throw badRequest("Prompt snippet is empty");
        }
        if (snippet.contains("{{") || snippet.contains("{%")) {
            throw badRequest("Prompt snippet must be static");
        }
        if (snippet.length() > MAX_SNIPPET_CHARS) {
            throw badRequest("Prompt snippet exceeds maximum length");
        }
        return snippet;
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    private static ResponseStatusException notFound(String message) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, message);
    }

    private record ParsedResolveRequest(Long projectId, String appKind, String appId, List<PromptReference> references) {
    }

    private record PromptReference(String key, Integer version, Long templateId) {
    }

    public record ResolvedPromptSnippet(String key, int version, String content) {
    }
}
