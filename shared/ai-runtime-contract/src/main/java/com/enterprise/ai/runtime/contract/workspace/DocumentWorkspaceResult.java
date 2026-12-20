package com.enterprise.ai.runtime.contract.workspace;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Validated, immutable representation of {@code metadata.workspaceResult} for {@code type='document'}.
 *
 * <p>All items are declarative suggestions, comments, highlights, controlled UI components, or
 * new document drafts bound to the exact {@code documentId} and {@code revision} supplied by the
 * user's turn input.</p>
 */
public final class DocumentWorkspaceResult implements WorkspaceResult {

    public static final String TYPE = DocumentWorkspace.TYPE;

    private static final Set<String> SUGGESTION_KEYS = Set.of(
            "blockId", "start", "end", "quote", "replacement", "reason", "source", "title");
    private static final Set<String> COMMENT_KEYS = Set.of("blockId", "start", "end", "quote", "text");
    private static final Set<String> HIGHLIGHT_KEYS = Set.of("blockId", "start", "end", "quote");

    private final String documentId;
    private final long revision;
    private final List<Suggestion> suggestions;
    private final List<Comment> comments;
    private final List<Highlight> highlights;
    private final List<WorkspaceComponent> components;
    private final String artifactId;
    private final String content;

    public record Suggestion(String blockId,
                             int start,
                             int end,
                             String quote,
                             String replacement,
                             String reason,
                             String source,
                             String title) {
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>(8);
            map.put("blockId", blockId);
            map.put("start", start);
            map.put("end", end);
            map.put("quote", quote);
            map.put("replacement", replacement);
            map.put("reason", reason);
            if (source != null) {
                map.put("source", source);
            }
            if (title != null) {
                map.put("title", title);
            }
            return Map.copyOf(map);
        }
    }

    public record Comment(String blockId, int start, int end, String quote, String text) {
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>(5);
            map.put("blockId", blockId);
            map.put("start", start);
            map.put("end", end);
            map.put("quote", quote);
            map.put("text", text);
            return Map.copyOf(map);
        }
    }

    public record Highlight(String blockId, int start, int end, String quote) {
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>(4);
            map.put("blockId", blockId);
            map.put("start", start);
            map.put("end", end);
            map.put("quote", quote);
            return Map.copyOf(map);
        }
    }

    private DocumentWorkspaceResult(String documentId,
                                    long revision,
                                    List<Suggestion> suggestions,
                                    List<Comment> comments,
                                    List<Highlight> highlights,
                                    List<WorkspaceComponent> components,
                                    String artifactId,
                                    String content) {
        this.documentId = documentId;
        this.revision = revision;
        this.suggestions = List.copyOf(suggestions);
        this.comments = List.copyOf(comments);
        this.highlights = List.copyOf(highlights);
        this.components = List.copyOf(components);
        this.artifactId = artifactId;
        this.content = content;
    }

    @Override
    public String type() {
        return TYPE;
    }

    public String documentId() {
        return documentId;
    }

    public long revision() {
        return revision;
    }

    public List<Suggestion> suggestions() {
        return suggestions;
    }

    public List<Comment> comments() {
        return comments;
    }

    public List<Highlight> highlights() {
        return highlights;
    }

    public List<WorkspaceComponent> components() {
        return components;
    }

    public String artifactId() {
        return artifactId;
    }

    public String content() {
        return content;
    }

    public static Suggestion parseSuggestion(DocumentWorkspace workspace, Object raw, String path) {
        if (workspace == null) {
            throw new WorkspaceValidationException("WORKSPACE_INVALID_INPUT", "workspace is required");
        }
        if (workspace.mode().isReadOnly()) {
            throw new WorkspaceValidationException("WORKSPACE_READ_ONLY",
                    "Workspace is read-only (mode=read); suggestions are not allowed");
        }
        Map<String, Object> map = WorkspaceSupport.requireObjectMap(raw, "WORKSPACE_INVALID_INPUT", path);
        WorkspaceSupport.requireAllowedKeys(map, SUGGESTION_KEYS, "WORKSPACE_INVALID_INPUT", path);
        String blockId = WorkspaceSupport.requireIdentifier(
                map.get("blockId"), WorkspaceLimits.MAX_ID_LENGTH, "WORKSPACE_RANGE_INVALID", path + ".blockId");
        int start = WorkspaceSupport.requireIntInRange(
                map.get("start"), 0, WorkspaceLimits.MAX_BLOCK_TEXT_LENGTH, "WORKSPACE_RANGE_INVALID", path + ".start");
        int end = WorkspaceSupport.requireIntInRange(
                map.get("end"), 0, WorkspaceLimits.MAX_BLOCK_TEXT_LENGTH, "WORKSPACE_RANGE_INVALID", path + ".end");
        String quote = WorkspaceSupport.requireText(
                map.get("quote"), WorkspaceLimits.MAX_BLOCK_TEXT_LENGTH, true, true,
                "WORKSPACE_QUOTE_MISMATCH", path + ".quote");
        workspace.validateSpan(blockId, start, end, quote, true, path);
        String replacement = WorkspaceSupport.requireText(
                map.get("replacement"), WorkspaceLimits.MAX_REPLACEMENT_LENGTH, true, true,
                "WORKSPACE_INVALID_INPUT", path + ".replacement");
        String reason = WorkspaceSupport.requireText(
                map.get("reason"), WorkspaceLimits.MAX_REASON_LENGTH, false, true,
                "WORKSPACE_INVALID_INPUT", path + ".reason");
        String source = WorkspaceSupport.optionalText(
                map.get("source"), WorkspaceLimits.MAX_SOURCE_LENGTH, false,
                "WORKSPACE_INVALID_INPUT", path + ".source");
        String title = WorkspaceSupport.optionalText(
                map.get("title"), WorkspaceLimits.MAX_TITLE_LENGTH, false,
                "WORKSPACE_INVALID_INPUT", path + ".title");
        return new Suggestion(blockId, start, end, quote, replacement, reason, source, title);
    }

    public static Comment parseComment(DocumentWorkspace workspace, Object raw, String path) {
        if (workspace == null) {
            throw new WorkspaceValidationException("WORKSPACE_INVALID_INPUT", "workspace is required");
        }
        if (workspace.mode().isReadOnly()) {
            throw new WorkspaceValidationException("WORKSPACE_READ_ONLY",
                    "Workspace is read-only (mode=read); comments are not allowed");
        }
        Map<String, Object> map = WorkspaceSupport.requireObjectMap(raw, "WORKSPACE_INVALID_INPUT", path);
        WorkspaceSupport.requireAllowedKeys(map, COMMENT_KEYS, "WORKSPACE_INVALID_INPUT", path);
        String blockId = WorkspaceSupport.requireIdentifier(
                map.get("blockId"), WorkspaceLimits.MAX_ID_LENGTH, "WORKSPACE_RANGE_INVALID", path + ".blockId");
        int start = WorkspaceSupport.requireIntInRange(
                map.get("start"), 0, WorkspaceLimits.MAX_BLOCK_TEXT_LENGTH, "WORKSPACE_RANGE_INVALID", path + ".start");
        int end = WorkspaceSupport.requireIntInRange(
                map.get("end"), 0, WorkspaceLimits.MAX_BLOCK_TEXT_LENGTH, "WORKSPACE_RANGE_INVALID", path + ".end");
        String quote = WorkspaceSupport.requireText(
                map.get("quote"), WorkspaceLimits.MAX_BLOCK_TEXT_LENGTH, false, true,
                "WORKSPACE_QUOTE_MISMATCH", path + ".quote");
        workspace.validateSpan(blockId, start, end, quote, false, path);
        String text = WorkspaceSupport.requireText(
                map.get("text"), WorkspaceLimits.MAX_COMMENT_TEXT_LENGTH, false, true,
                "WORKSPACE_INVALID_INPUT", path + ".text");
        return new Comment(blockId, start, end, quote, text);
    }

    public static Highlight parseHighlight(DocumentWorkspace workspace, Object raw, String path) {
        if (workspace == null) {
            throw new WorkspaceValidationException("WORKSPACE_INVALID_INPUT", "workspace is required");
        }
        if (workspace.mode().isReadOnly()) {
            throw new WorkspaceValidationException("WORKSPACE_READ_ONLY",
                    "Workspace is read-only (mode=read); highlights are not allowed");
        }
        Map<String, Object> map = WorkspaceSupport.requireObjectMap(raw, "WORKSPACE_INVALID_INPUT", path);
        WorkspaceSupport.requireAllowedKeys(map, HIGHLIGHT_KEYS, "WORKSPACE_INVALID_INPUT", path);
        String blockId = WorkspaceSupport.requireIdentifier(
                map.get("blockId"), WorkspaceLimits.MAX_ID_LENGTH, "WORKSPACE_RANGE_INVALID", path + ".blockId");
        int start = WorkspaceSupport.requireIntInRange(
                map.get("start"), 0, WorkspaceLimits.MAX_BLOCK_TEXT_LENGTH, "WORKSPACE_RANGE_INVALID", path + ".start");
        int end = WorkspaceSupport.requireIntInRange(
                map.get("end"), 0, WorkspaceLimits.MAX_BLOCK_TEXT_LENGTH, "WORKSPACE_RANGE_INVALID", path + ".end");
        String quote = WorkspaceSupport.requireText(
                map.get("quote"), WorkspaceLimits.MAX_BLOCK_TEXT_LENGTH, false, true,
                "WORKSPACE_QUOTE_MISMATCH", path + ".quote");
        workspace.validateSpan(blockId, start, end, quote, false, path);
        return new Highlight(blockId, start, end, quote);
    }

    public static DocumentWorkspaceResult validated(DocumentWorkspace workspace,
                                                    List<Suggestion> suggestions,
                                                    List<Comment> comments,
                                                    List<Highlight> highlights,
                                                    List<WorkspaceComponent> components,
                                                    String artifactId,
                                                    String content) {
        if (workspace == null) {
            throw new WorkspaceValidationException("WORKSPACE_INVALID_INPUT", "workspace is required");
        }
        List<Suggestion> safeSuggestions = suggestions == null ? List.of() : new ArrayList<>(suggestions);
        List<Comment> safeComments = comments == null ? List.of() : new ArrayList<>(comments);
        List<Highlight> safeHighlights = highlights == null ? List.of() : new ArrayList<>(highlights);
        List<WorkspaceComponent> safeComponents = components == null
                ? List.of() : WorkspaceComponents.parseList(components);

        if (workspace.mode().isReadOnly()
                && (!safeSuggestions.isEmpty()
                    || !safeComments.isEmpty()
                    || !safeHighlights.isEmpty()
                    || artifactId != null
                    || content != null)) {
            throw new WorkspaceValidationException("WORKSPACE_READ_ONLY",
                    "Workspace is read-only (mode=read); mutations and new document outputs are forbidden");
        }
        if (safeSuggestions.size() > WorkspaceLimits.MAX_SUGGESTIONS) {
            throw new WorkspaceValidationException("WORKSPACE_LIMIT_EXCEEDED",
                    "suggestions exceeds maximum count of " + WorkspaceLimits.MAX_SUGGESTIONS);
        }
        if (safeComments.size() > WorkspaceLimits.MAX_COMMENTS) {
            throw new WorkspaceValidationException("WORKSPACE_LIMIT_EXCEEDED",
                    "comments exceeds maximum count of " + WorkspaceLimits.MAX_COMMENTS);
        }
        if (safeHighlights.size() > WorkspaceLimits.MAX_HIGHLIGHTS) {
            throw new WorkspaceValidationException("WORKSPACE_LIMIT_EXCEEDED",
                    "highlights exceeds maximum count of " + WorkspaceLimits.MAX_HIGHLIGHTS);
        }
        for (int i = 0; i < safeSuggestions.size(); i++) {
            Suggestion item = safeSuggestions.get(i);
            if (item == null) {
                throw new WorkspaceValidationException("WORKSPACE_INVALID_INPUT", "suggestions[" + i + "] is null");
            }
            workspace.validateSpan(item.blockId(), item.start(), item.end(), item.quote(), true,
                    "suggestions[" + i + "]");
            WorkspaceSupport.requireText(item.replacement(), WorkspaceLimits.MAX_REPLACEMENT_LENGTH, true, true,
                    "WORKSPACE_INVALID_INPUT", "suggestions[" + i + "].replacement");
            WorkspaceSupport.requireText(item.reason(), WorkspaceLimits.MAX_REASON_LENGTH, false, true,
                    "WORKSPACE_INVALID_INPUT", "suggestions[" + i + "].reason");
            if (item.source() != null) {
                WorkspaceSupport.requireText(item.source(), WorkspaceLimits.MAX_SOURCE_LENGTH, false, false,
                        "WORKSPACE_INVALID_INPUT", "suggestions[" + i + "].source");
            }
            if (item.title() != null) {
                WorkspaceSupport.requireText(item.title(), WorkspaceLimits.MAX_TITLE_LENGTH, false, false,
                        "WORKSPACE_INVALID_INPUT", "suggestions[" + i + "].title");
            }
        }
        for (int i = 0; i < safeComments.size(); i++) {
            Comment item = safeComments.get(i);
            if (item == null) {
                throw new WorkspaceValidationException("WORKSPACE_INVALID_INPUT", "comments[" + i + "] is null");
            }
            workspace.validateSpan(item.blockId(), item.start(), item.end(), item.quote(), false,
                    "comments[" + i + "]");
            WorkspaceSupport.requireText(item.text(), WorkspaceLimits.MAX_COMMENT_TEXT_LENGTH, false, true,
                    "WORKSPACE_INVALID_INPUT", "comments[" + i + "].text");
        }
        for (int i = 0; i < safeHighlights.size(); i++) {
            Highlight item = safeHighlights.get(i);
            if (item == null) {
                throw new WorkspaceValidationException("WORKSPACE_INVALID_INPUT", "highlights[" + i + "] is null");
            }
            workspace.validateSpan(item.blockId(), item.start(), item.end(), item.quote(), false,
                    "highlights[" + i + "]");
        }
        String cleanArtifactId = artifactId == null ? null
                : WorkspaceSupport.requireIdentifier(
                        artifactId, WorkspaceLimits.MAX_ID_LENGTH, "WORKSPACE_INVALID_INPUT", "artifactId");
        String cleanContent = content == null ? null
                : WorkspaceSupport.requireText(
                        content, WorkspaceLimits.MAX_NEW_DOCUMENT_CONTENT_LENGTH, false, true,
                        "WORKSPACE_INVALID_INPUT", "content");

        return new DocumentWorkspaceResult(
                workspace.documentId(),
                workspace.revision(),
                safeSuggestions,
                safeComments,
                safeHighlights,
                safeComponents,
                cleanArtifactId,
                cleanContent);
    }

    @Override
    public Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>(9);
        map.put("type", TYPE);
        map.put("documentId", documentId);
        map.put("revision", WorkspaceSupport.compactNumber(revision));
        map.put("suggestions", suggestions.stream().map(Suggestion::toMap).toList());
        map.put("comments", comments.stream().map(Comment::toMap).toList());
        map.put("highlights", highlights.stream().map(Highlight::toMap).toList());
        map.put("components", components.stream().map(WorkspaceComponent::toMap).toList());
        if (artifactId != null) {
            map.put("artifactId", artifactId);
        }
        if (content != null) {
            map.put("content", content);
        }
        return Map.copyOf(map);
    }
}
