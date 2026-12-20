package com.enterprise.ai.control.internal;

import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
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
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Runtime-facing internal boundary for resolving project-scoped static prompt snippets.
 * Runtime sends only the trusted owning projectId and prompt references; Control resolves
 * the canonical projectCode from Capability and fetches same-project templates without
 * leaking sensitive details on rejection.
 */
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

    @PostMapping(value = "/resolve", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<List<ResolvedPromptSnippet>> resolve(
            HttpServletRequest request,
            @RequestBody(required = false) byte[] exactBody) {
        byte[] rawBody = exactBody == null ? new byte[0] : exactBody;
        authVerifier.requireRuntime(request, rawBody);

        ParsedResolveRequest parsed = parseAndValidateRequest(rawBody);
        String projectCode = resolveProjectCode(parsed.projectId());

        List<ResolvedPromptSnippet> resolved = new ArrayList<>(parsed.references().size());
        long totalChars = 0L;
        for (PromptReference reference : parsed.references()) {
            PromptVersionView view = fetchPrompt(projectCode, reference);
            verifyPromptOwnershipAndVersion(projectCode, reference, view);
            String snippet = extractAndValidateStaticSnippet(view);
            totalChars += snippet.length();
            if (totalChars > MAX_TOTAL_CHARS) {
                throw badRequest("Resolved prompt content exceeds total character limit");
            }
            resolved.add(new ResolvedPromptSnippet(view.promptKey(), view.version(), snippet));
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

        Iterator<String> rootFields = root.fieldNames();
        while (rootFields.hasNext()) {
            String field = rootFields.next();
            if (!"projectId".equals(field) && !"references".equals(field)) {
                throw badRequest("Prompt resolution request is invalid");
            }
        }

        JsonNode projectIdNode = root.get("projectId");
        if (projectIdNode == null || !projectIdNode.isIntegralNumber() || !projectIdNode.canConvertToLong()) {
            throw badRequest("Prompt resolution request is invalid");
        }
        long projectId = projectIdNode.longValue();
        if (projectId <= 0L) {
            throw badRequest("Prompt resolution request is invalid");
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
        for (JsonNode item : referencesNode) {
            references.add(parseReference(item));
        }
        return new ParsedResolveRequest(projectId, List.copyOf(references));
    }

    private static PromptReference parseReference(JsonNode item) {
        if (item == null || !item.isObject()) {
            throw badRequest("Prompt resolution request is invalid");
        }
        Iterator<String> itemFields = item.fieldNames();
        while (itemFields.hasNext()) {
            String field = itemFields.next();
            if (!"key".equals(field) && !"version".equals(field)) {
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
        return new PromptReference(key, version);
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
        verifyReturnedProjectId(project.get("id"), projectId);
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
        if (candidate == null) {
            return;
        }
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
        } else if (candidate instanceof String text) {
            String trimmed = text.trim();
            if (trimmed.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Prompt project lookup unavailable");
            }
            try {
                actual = Long.parseLong(trimmed);
            } catch (NumberFormatException ex) {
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
        if (!projectCode.equals(view.projectCode()) || !reference.key().equals(view.promptKey())) {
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

    private record ParsedResolveRequest(long projectId, List<PromptReference> references) {
    }

    private record PromptReference(String key, Integer version) {
    }

    public record ResolvedPromptSnippet(String key, int version, String content) {
    }
}
