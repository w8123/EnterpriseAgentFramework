package com.enterprise.ai.capability.internal;

import com.enterprise.ai.capability.catalog.httpapi.HttpApiCatalogService;
import com.enterprise.ai.common.capability.InternalToolContracts;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.stream.Stream;

/** Only the signed Control caller can read current owner facts. No credential material or employee values. */
@RestController
@RequiredArgsConstructor
public class InternalToolContractsController {
    private final CapabilityToolLookupService methods;
    private final HttpApiCatalogService apis;
    private final InputDefaultPolicyService defaults;

    @PostMapping("/internal/capability/internal-tool-contracts")
    @Transactional(readOnly = true)
    public InternalToolContracts.Result read(@RequestBody InternalToolContracts.Request request) {
        if (request == null || request.projectId() <= 0 || request.projectCode() == null
                || request.projectCode().isBlank() || request.projectCode().length() > 96
                || request.methods() == null || request.apis() == null
                || request.methods().size() + request.apis().size() > InternalToolContracts.BATCH_SIZE
                || Stream.concat(request.methods().stream(), request.apis().stream()).anyMatch(ref ->
                        ref == null || ref.isBlank() || ref.length() > 512 || !ref.equals(ref.trim()))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请核对项目和操作范围");
        }
        var code = request.projectCode();
        var methodRows = methods.definitions(request.projectId(), code, request.methods());
        var apiRows = apis.mcpContracts(request.projectId(), code, request.apis());
        return new InternalToolContracts.Result(request.projectId(), code, methodRows, apiRows,
                request.includeDefaults() ? defaults.enabledDefaults(code, methodRows, apiRows) : List.of());
    }
}
