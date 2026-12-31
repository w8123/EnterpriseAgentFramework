package com.enterprise.ai.control.resources;

import com.enterprise.ai.common.resources.SdkResourceBinding;
import com.enterprise.ai.control.internalauth.ControlInternalServiceAuthVerifier;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.HashSet;
import java.util.Objects;

@RestController
@RequiredArgsConstructor
public class SdkResourceGrantInternalController {
    private final ControlInternalServiceAuthVerifier auth;
    private final ProjectResourceGrants grants;
    private final GrantedProjectModelCatalog models;
    private final ObjectMapper json;

    @PostMapping(value = "/internal/control/sdk-resource-grants/check", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<SdkResourceBinding.Decision> check(HttpServletRequest servlet) throws IOException {
        byte[] exactBody = servlet.getInputStream().readNBytes(131_073);
        if (exactBody.length > 131_072) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
        auth.requireRuntime(servlet, exactBody);
        SdkResourceBinding.Check request;
        try {
            request = json.readerFor(SdkResourceBinding.Check.class).with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readValue(exactBody);
        } catch (IOException invalid) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "invalid SDK grant check");
        }
        if (request == null || request.bindings() == null || request.bindings().isEmpty()
                || request.bindings().size() > 256) throw ProjectResourceGrants.denied();
        var project = grants.require(request.projectId(), request.projectCode());
        var definitionModels = project.definitionModels();
        var definitionKnowledge = project.definitionKnowledge();
        var checkedModels = new HashSet<String>();
        for (var pin : request.bindings()) {
            if (pin == null || pin.kind() == null || pin.alias() == null || pin.alias().isBlank()
                    || pin.target() == null || pin.target().isBlank()) throw ProjectResourceGrants.denied();
            switch (pin.kind()) {
                case "MODEL", "MODEL_OCR", "MODEL_TTS", "MODEL_ASR" -> {
                    if (pin.workspaceId() != null || !pin.target().equals(definitionModels.get(pin.alias())))
                        throw ProjectResourceGrants.denied();
                    if (checkedModels.add(pin.kind() + ":" + pin.target())) {
                        try {
                            if ("MODEL".equals(pin.kind())) models.resolveGrantedProjectModel(request.projectCode(), pin.target());
                            else models.resolve(request.projectCode(), pin.target(), pin.kind().substring("MODEL_".length()));
                        }
                        catch (IllegalArgumentException unavailable) { throw ProjectResourceGrants.denied(); }
                    }
                }
                case "KNOWLEDGE" -> {
                    Long baseId = definitionKnowledge.get(pin.alias());
                    if (baseId == null || baseId <= 0 || !pin.target().equals(Long.toString(baseId))
                            || !Objects.equals(project.getWorkspaceId(), pin.workspaceId())) throw ProjectResourceGrants.denied();
                }
                case "EXECUTOR" -> {
                    if (pin.workspaceId() != null || !"ANALYZE_READONLY".equals(pin.target())
                            || !pin.target().equals(project.getExecutors().get(pin.alias()))) throw ProjectResourceGrants.denied();
                }
                default -> throw ProjectResourceGrants.denied();
            }
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new SdkResourceBinding.Decision(true));
    }
}
