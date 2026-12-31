package com.enterprise.ai.control.capability;

import com.enterprise.ai.control.client.capability.CapabilitySemanticClient;
import com.enterprise.ai.control.mcp.application.port.PageSemanticDirectory;
import feign.FeignException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@RestController
@RequestMapping("/api/registry/projects/{projectCode}/semantics")
@RequiredArgsConstructor
public class ProjectSemanticController {
    private final CapabilitySemanticClient client;
    private final PageSemanticDirectory pages;

    @GetMapping
    public ResponseEntity<?> overview(@PathVariable String projectCode) {
        return withPages(projectCode, client.get(projectCode, null, null, null, 1, 0, null));
    }

    @GetMapping("/cards")
    public ResponseEntity<?> cards(@PathVariable String projectCode, @RequestParam(required = false) List<String> qualifiedName,
                                   @RequestParam(required = false) String module, @RequestParam(required = false) String keyword,
                                   @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int pageSize,
                                   @RequestParam(required = false) String projection) {
        if (projection != null && !"directory".equals(projection))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不支持的业务语义查询方式");
        var result = client.get(projectCode, qualifiedName, module, keyword, page, pageSize, projection);
        return projection == null && qualifiedName != null && qualifiedName.size() == 1 && pageSize == 1
                ? withPages(projectCode, result) : response(result);
    }

    private ResponseEntity<?> withPages(String code, Map<String, Object> result) {
        if (!code.equals(result.get("projectCode")) || !(result.get("projectId") instanceof Number id))
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "无法确认项目语义归属");
        var body = new LinkedHashMap<>(result);
        body.put("registeredPages", pages.active(id.longValue(), code));
        return response(body);
    }

    @PutMapping("/glossary")
    public ResponseEntity<?> glossary(@PathVariable String projectCode, @RequestBody Map<String, Object> body) {
        var editable = Set.of("domains", "glossary", "objects", "displayItems");
        if (body.keySet().stream().noneMatch(editable::contains)
                || body.keySet().stream().anyMatch(k -> !editable.contains(k) && !Set.of("preview", "expectedRevision").contains(k)))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "仅支持保存板块、词条、业务对象和展示项");
        var command = new LinkedHashMap<>(body);
        command.put("source", "CONSOLE");
        return response(client.upsert(projectCode, command));
    }

    @PutMapping("/cards")
    public ResponseEntity<?> saveCard(@PathVariable String projectCode, @RequestBody Map<String, Object> card) {
        return response(client.upsert(projectCode, Map.of("source", "CONSOLE", "cards", List.of(card))));
    }

    @PostMapping("/disputes/{disputeId}/resolve")
    public ResponseEntity<?> resolve(@PathVariable String projectCode, @PathVariable String disputeId,
                                     @RequestBody Map<String, Object> body) {
        return response(client.resolve(projectCode, disputeId, body));
    }

    @ExceptionHandler(FeignException.BadRequest.class)
    public ResponseEntity<?> invalid() {
        return ResponseEntity.badRequest().body(Map.of("message", "请检查项目、能力标识、语义字段和裁决选项"));
    }

    private static ResponseEntity<?> response(Map<String, Object> body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
