package com.enterprise.ai.control.platform;

import com.enterprise.ai.control.memory.PersonalMemoryManagement;
import com.enterprise.ai.control.memory.PersonalMemoryManagement.Preferences;
import com.enterprise.ai.control.memory.PersonalMemoryManagement.Decision;
import com.enterprise.ai.control.memory.PersonalMemoryManagement.Preview;
import com.enterprise.ai.control.memory.PersonalMemorySettingsService.Settings;
import com.enterprise.ai.control.memory.PersonalMemoryProposalService.Receipt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.PutMapping;
import com.enterprise.ai.control.memory.PersonalMemoryGroupService;
import com.enterprise.ai.control.memory.PersonalInputDefaultService;
import com.enterprise.ai.control.memory.PersonalInputDefaultStore;
import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal;
import com.enterprise.ai.control.memory.PersonalMemoryService;
import com.enterprise.ai.control.memory.PersonalMemoryService.EraseAllCommand;
import com.enterprise.ai.control.memory.PersonalMemoryService.EraseAllView;
import com.enterprise.ai.control.memory.PersonalMemoryService.ForgetView;
import com.enterprise.ai.control.memory.PersonalMemoryService.MemoryPage;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.Locale;
import java.util.function.Function;

/**
 * The embedded-chat end user's own memories (嵌入式对话 · 我的记忆).
 *
 * <p>The owner is the same one embedded chat recalls and writes for: the verified embed token's tenant and
 * business system and external user. Nothing in the request can name another owner.
 */
@RestController
@RequestMapping("/api/embed/memories")
@RequiredArgsConstructor
public class EmbedPersonalMemoryController {

    private final PlatformEmbedTokenService tokenService;
    private final PersonalMemoryService memoryService;
    private PersonalInputDefaultService inputDefaults;

    @org.springframework.beans.factory.annotation.Autowired
    void setInputDefaults(PersonalInputDefaultService inputDefaults) { this.inputDefaults = inputDefaults; }

    @Autowired
    private PersonalMemoryManagement management;
    @Autowired
    private PersonalMemoryGroupService groupService;

    @GetMapping("/tree")
    public ResponseEntity<ApiResult<PersonalMemoryGroupService.TreeView>> tree(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        return handle(authorization, groupService::tree);
    }

    @GetMapping("/preferences")
    public ResponseEntity<ApiResult<Preferences>> preferences(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        return handle(authorization, owner -> management.preferences(owner));
    }

    @PutMapping("/preferences")
    public ResponseEntity<ApiResult<Settings>> configure(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization, @RequestBody Settings value) {
        return handle(authorization, owner -> management.configure(owner, value));
    }

    @PostMapping("/proposals/{id}")
    public ResponseEntity<ApiResult<Receipt>> decide(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization, @PathVariable String id, @RequestBody Decision decision) {
        return handle(authorization, owner -> management.decide(owner, id, decision));
    }

    @GetMapping("/erase-preview")
    public ResponseEntity<ApiResult<Preview>> preview(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        return handle(authorization, owner -> management.preview(owner));
    }

    @GetMapping("/input-defaults")
    public ResponseEntity<ApiResult<PersonalInputDefaultService.View>> defaults(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        return handle(authorization,inputDefaults::list);
    }

    @org.springframework.web.bind.annotation.PutMapping("/input-defaults")
    public ResponseEntity<ApiResult<PersonalInputDefaultStore.Item>> saveDefault(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestBody PersonalInputDefaultService.Change command) {
        return handle(authorization,owner -> inputDefaults.save(owner,command));
    }

    @DeleteMapping("/input-defaults/{id}")
    public ResponseEntity<ApiResult<Boolean>> deleteDefault(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @PathVariable long id,@RequestParam long revision) {
        return handle(authorization,owner -> inputDefaults.delete(owner,id,revision));
    }

    @GetMapping
    public ResponseEntity<ApiResult<MemoryPage>> list(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestParam(required = false) String scope,
            @RequestParam(required = false) Long groupId,
            @RequestParam(required = false) String agentId,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "50") Integer limit,
            @RequestParam(defaultValue = "0") Integer offset) {
        return handle(authorization, owner -> memoryService.list(owner, scope, groupId, agentId, keyword, limit, offset));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<ApiResult<ForgetView>> forget(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @PathVariable Long id, @RequestParam String expectedRevision) {
        return handle(authorization, owner -> memoryService.forget(owner, id, expectedRevision));
    }

    @PostMapping("/erase-all")
    public ResponseEntity<ApiResult<EraseAllView>> eraseAll(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestBody EraseAllCommand command) {
        return handle(authorization, owner -> management.erase(owner, command));
    }

    private <T> ResponseEntity<ApiResult<T>> handle(String authorization, Function<PersonalMemoryPrincipal, T> action) {
        PersonalMemoryPrincipal owner;
        try {
            owner = owner(authorization);
        } catch (PlatformEmbedTokenException ex) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(ApiResult.fail(401, ex.getMessage()));
        }
        try {
            return ResponseEntity.ok(ApiResult.ok(action.apply(owner)));
        } catch (ResponseStatusException ex) {
            int status = ex.getStatusCode().value();
            return ResponseEntity.status(status).body(ApiResult.fail(status, ex.getReason()));
        }
    }

    PersonalMemoryPrincipal owner(String authorization) {
        if (!StringUtils.hasText(authorization) || !authorization.startsWith("Bearer ")) {
            throw new PlatformEmbedTokenException("Authorization Bearer embed token is required");
        }
        PlatformEmbedTokenClaims claims = tokenService.verify(authorization.substring("Bearer ".length()).trim());
        if (!StringUtils.hasText(claims.getExternalUserId()) || !StringUtils.hasText(claims.getTenantId())
                || !StringUtils.hasText(claims.getProjectCode())) {
            throw new PlatformEmbedTokenException("embed token identity is incomplete");
        }
        return PersonalMemoryPrincipal.business(claims.getTenantId().trim().toLowerCase(Locale.ROOT),
                claims.getExternalUserId().trim(), claims.getProjectCode().trim());
    }
}
