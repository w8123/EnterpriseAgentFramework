package com.enterprise.ai.runtime.sandbox;

import com.enterprise.ai.runtime.sandbox.OfficeWorkspaceStore.Artifact;
import com.enterprise.ai.runtime.sandbox.OfficeWorkspaceStore.Scope;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

@Service
public class OfficeInbox {
    private static final String INBOX_SESSION = "@office-inbox";
    private static final int MAX_RECIPIENT_LENGTH = 128;
    private static final Pattern RECIPIENT_PATTERN = Pattern.compile(
            "^[\\p{L}\\p{N}](?:[\\p{L}\\p{M}\\p{N}._+-]*[\\p{L}\\p{M}\\p{N}])?"
                    + "(?:@[\\p{L}\\p{N}](?:[\\p{L}\\p{M}\\p{N}-]*[\\p{L}\\p{M}\\p{N}])?"
                    + "(?:\\.[\\p{L}\\p{N}](?:[\\p{L}\\p{M}\\p{N}-]*[\\p{L}\\p{M}\\p{N}])?)+)?$");

    private final OfficeWorkspaceStore store;

    public OfficeInbox(OfficeWorkspaceStore store) {
        this.store = Objects.requireNonNull(store, "store");
    }

    public static OfficeWorkspaceStore.Scope scope(
            String tenantId, String userId, String projectCode, String agentId) {
        return new Scope(tenantId, userId, projectCode, agentId, INBOX_SESSION, 0L);
    }

    public Artifact share(Scope sender, String fileId, String recipientId) {
        requireChatScope(sender);
        requireFileId(fileId);
        validateRecipient(recipientId, sender.userId());
        return copy(sender, scope(sender.tenantId(), recipientId, sender.projectCode(), sender.agentId()), fileId, "shared");
    }

    public Artifact receive(Scope current, String fileId) {
        requireChatScope(current);
        requireFileId(fileId);
        return copy(scope(current.tenantId(), current.userId(), current.projectCode(), current.agentId()), current, fileId, "received");
    }

    private Artifact copy(Scope source, Scope target, String fileId, String skill) {
        OfficeWorkspaceStore.Download download = store.download(source, fileId);
        SkillSandboxExecutor.WorkspaceFile file = OfficeFiles.upload(download.artifact().name(), download.contentBase64());
        return store.publish(target, List.of(file), skill, UUID.randomUUID().toString(), List.of()).get(0);
    }

    private static void requireChatScope(Scope scope) {
        if (scope == null || isBlank(scope.tenantId()) || isBlank(scope.userId())
                || isBlank(scope.sessionId()) || INBOX_SESSION.equals(scope.sessionId().trim())) {
            throw new IllegalArgumentException("Valid chat session scope required");
        }
    }

    private static void requireFileId(String fileId) {
        if (isBlank(fileId)) {
            throw new IllegalArgumentException("fileId required");
        }
    }

    private static void validateRecipient(String recipientId, String senderUserId) {
        if (recipientId == null || recipientId.isEmpty() || recipientId.length() > MAX_RECIPIENT_LENGTH
                || recipientId.contains("..") || recipientId.equals(senderUserId)
                || recipientId.equals(senderUserId.trim()) || !RECIPIENT_PATTERN.matcher(recipientId).matches()) {
            throw new IllegalArgumentException("Invalid recipientId");
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
