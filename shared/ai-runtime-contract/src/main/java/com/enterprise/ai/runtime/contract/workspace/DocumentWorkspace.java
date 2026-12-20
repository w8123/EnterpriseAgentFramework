package com.enterprise.ai.runtime.contract.workspace;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Validated, immutable representation of an untrusted {@code type='document'} Agent workspace context.
 *
 * <p>All character offsets ({@code start}, {@code end}) use UTF-16 code-unit indexing with
 * left-closed, right-open semantics {@code [start, end)}, and {@code quote} must exactly match
 * the referenced block text slice.</p>
 */
public final class DocumentWorkspace implements WorkspaceInput {

    public static final String TYPE = "document";

    private static final Set<String> ALLOWED_TOP_KEYS = Set.of(
            "type", "documentId", "revision", "title", "mode", "blocks", "selection", "layout");
    private static final Set<String> ALLOWED_BLOCK_KEYS = Set.of("id", "kind", "text");
    private static final Set<String> ALLOWED_SELECTION_KEYS = Set.of("blockId", "start", "end", "quote");
    private static final Set<String> ALLOWED_LAYOUT_KEYS = Set.of("layoutId", "pages", "blocks");
    private static final Set<String> ALLOWED_LAYOUT_BLOCK_KEYS = Set.of(
            "blockId", "page", "x", "y", "width", "height");

    private final String documentId;
    private final long revision;
    private final String title;
    private final WorkspaceMode mode;
    private final List<Block> blocks;
    private final Map<String, Block> blocksById;
    private final Selection selection;
    private final Layout layout;

    public record Block(String id, String kind, String text) {
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>(4);
            map.put("id", id);
            map.put("kind", kind);
            map.put("text", text);
            return Map.copyOf(map);
        }
    }

    public record Selection(String blockId, int start, int end, String quote) {
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>(4);
            map.put("blockId", blockId);
            map.put("start", start);
            map.put("end", end);
            map.put("quote", quote);
            return Map.copyOf(map);
        }
    }

    public record LayoutBlock(String blockId, int page, double x, double y, double width, double height) {
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>(6);
            map.put("blockId", blockId);
            map.put("page", page);
            map.put("x", WorkspaceSupport.compactDouble(x));
            map.put("y", WorkspaceSupport.compactDouble(y));
            map.put("width", WorkspaceSupport.compactDouble(width));
            map.put("height", WorkspaceSupport.compactDouble(height));
            return Map.copyOf(map);
        }
    }

    public record Layout(String layoutId, int pages, List<LayoutBlock> blocks) {
        public Layout {
            blocks = blocks == null ? List.of() : List.copyOf(blocks);
        }

        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>(4);
            map.put("layoutId", layoutId);
            map.put("pages", pages);
            map.put("blocks", blocks.stream().map(LayoutBlock::toMap).toList());
            return Map.copyOf(map);
        }
    }

    public DocumentWorkspace(String documentId,
                             long revision,
                             String title,
                             WorkspaceMode mode,
                             List<Block> blocks,
                             Selection selection,
                             Layout layout) {
        this.documentId = WorkspaceSupport.requireIdentifier(
                documentId, WorkspaceLimits.MAX_ID_LENGTH, "WORKSPACE_INVALID_INPUT", "workspace.documentId");
        if (revision < 0L) {
            throw new WorkspaceValidationException("WORKSPACE_INVALID_INPUT", "workspace.revision must be >= 0");
        }
        this.revision = revision;
        this.title = WorkspaceSupport.requireText(
                title, WorkspaceLimits.MAX_TITLE_LENGTH, true, false, "WORKSPACE_INVALID_INPUT", "workspace.title");
        if (mode == null) {
            throw new WorkspaceValidationException("WORKSPACE_INVALID_MODE", "workspace.mode is required");
        }
        this.mode = mode;
        if (blocks == null) {
            throw new WorkspaceValidationException("WORKSPACE_INVALID_INPUT", "workspace.blocks is required");
        }
        if (blocks.size() > WorkspaceLimits.MAX_BLOCKS) {
            throw new WorkspaceValidationException("WORKSPACE_LIMIT_EXCEEDED",
                    "workspace.blocks exceeds maximum count of " + WorkspaceLimits.MAX_BLOCKS);
        }
        Map<String, Block> indexed = new LinkedHashMap<>(blocks.size());
        List<Block> normalizedBlocks = new ArrayList<>(blocks.size());
        int totalChars = 0;
        for (int i = 0; i < blocks.size(); i++) {
            Block block = blocks.get(i);
            if (block == null) {
                throw new WorkspaceValidationException("WORKSPACE_INVALID_INPUT",
                        "workspace.blocks[" + i + "] must not be null");
            }
            String id = WorkspaceSupport.requireIdentifier(
                    block.id(), WorkspaceLimits.MAX_ID_LENGTH, "WORKSPACE_INVALID_INPUT", "blocks[" + i + "].id");
            String kind = WorkspaceSupport.requireIdentifier(
                    block.kind(), WorkspaceLimits.MAX_KIND_LENGTH, "WORKSPACE_INVALID_INPUT", "blocks[" + i + "].kind");
            String text = WorkspaceSupport.requireText(
                    block.text(), WorkspaceLimits.MAX_BLOCK_TEXT_LENGTH, true, true,
                    "WORKSPACE_INVALID_INPUT", "blocks[" + i + "].text");
            totalChars += text.length();
            if (totalChars > WorkspaceLimits.MAX_TOTAL_TEXT_LENGTH) {
                throw new WorkspaceValidationException("WORKSPACE_LIMIT_EXCEEDED",
                        "workspace total block text exceeds maximum length of " + WorkspaceLimits.MAX_TOTAL_TEXT_LENGTH);
            }
            Block clean = new Block(id, kind, text);
            if (indexed.putIfAbsent(id, clean) != null) {
                throw new WorkspaceValidationException("WORKSPACE_INVALID_INPUT",
                        "Duplicate block id in workspace.blocks: " + id);
            }
            normalizedBlocks.add(clean);
        }
        this.blocks = List.copyOf(normalizedBlocks);
        this.blocksById = Map.copyOf(indexed);
        if (selection != null) {
            validateSpan(selection.blockId(), selection.start(), selection.end(), selection.quote(), true,
                    "workspace.selection");
        }
        this.selection = selection;
        if (layout != null) {
            validateLayout(layout, this.blocksById);
        }
        this.layout = layout;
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

    public String title() {
        return title;
    }

    public WorkspaceMode mode() {
        return mode;
    }

    public List<Block> blocks() {
        return blocks;
    }

    public Selection selection() {
        return selection;
    }

    public Layout layout() {
        return layout;
    }

    public Block findBlock(String blockId) {
        return blockId == null ? null : blocksById.get(blockId);
    }

    /**
     * Validates a UTF-16 {@code [start, end)} span and exact {@code quote} match against this document.
     */
    public Block validateSpan(String blockId,
                              int start,
                              int end,
                              String quote,
                              boolean allowEmptySpan,
                              String context) {
        if (blockId == null || blockId.isBlank()) {
            throw new WorkspaceValidationException("WORKSPACE_RANGE_INVALID", context + ".blockId is required");
        }
        Block block = blocksById.get(blockId.trim());
        if (block == null) {
            throw new WorkspaceValidationException("WORKSPACE_RANGE_INVALID",
                    context + ".blockId does not exist in workspace document: " + blockId);
        }
        String text = block.text();
        if (start < 0 || end > text.length() || (allowEmptySpan ? start > end : start >= end)) {
            throw new WorkspaceValidationException("WORKSPACE_RANGE_INVALID",
                    context + " UTF-16 range [" + start + ", " + end + ") is out of bounds for block '"
                            + block.id() + "' (length=" + text.length() + ")");
        }
        if (WorkspaceSupport.isSurrogateSplit(text, start) || WorkspaceSupport.isSurrogateSplit(text, end)) {
            throw new WorkspaceValidationException("WORKSPACE_RANGE_INVALID",
                    context + " UTF-16 range [" + start + ", " + end + ") splits a surrogate pair");
        }
        if (quote == null) {
            throw new WorkspaceValidationException("WORKSPACE_QUOTE_MISMATCH", context + ".quote is required");
        }
        String expected = text.substring(start, end);
        if (!expected.equals(quote)) {
            throw new WorkspaceValidationException("WORKSPACE_QUOTE_MISMATCH",
                    context + ".quote does not exactly match document text at [" + start + ", " + end + ")");
        }
        return block;
    }

    public static DocumentWorkspace parse(Object raw) {
        if (raw instanceof DocumentWorkspace existing) {
            return existing;
        }
        Map<String, Object> map = WorkspaceSupport.requireObjectMap(raw, "WORKSPACE_INVALID_INPUT", "workspace");
        WorkspaceSupport.requireAllowedKeys(map, ALLOWED_TOP_KEYS, "WORKSPACE_INVALID_INPUT", "workspace");
        Object rawType = map.get("type");
        if (!(rawType instanceof String typeStr) || !TYPE.equals(typeStr.trim())) {
            throw new WorkspaceValidationException("WORKSPACE_UNSUPPORTED_TYPE",
                    "workspace.type must be 'document'");
        }
        String documentId = WorkspaceSupport.requireIdentifier(
                map.get("documentId"), WorkspaceLimits.MAX_ID_LENGTH,
                "WORKSPACE_INVALID_INPUT", "workspace.documentId");
        long revision = WorkspaceSupport.requireNonNegativeLong(
                map.get("revision"), "WORKSPACE_INVALID_INPUT", "workspace.revision");
        String title = WorkspaceSupport.requireText(
                map.get("title"), WorkspaceLimits.MAX_TITLE_LENGTH, true, false,
                "WORKSPACE_INVALID_INPUT", "workspace.title");
        WorkspaceMode mode = WorkspaceMode.parse(map.get("mode"));

        Object rawBlocks = map.get("blocks");
        if (!(rawBlocks instanceof List<?> blockList)) {
            throw new WorkspaceValidationException("WORKSPACE_INVALID_INPUT", "workspace.blocks must be an array");
        }
        if (blockList.size() > WorkspaceLimits.MAX_BLOCKS) {
            throw new WorkspaceValidationException("WORKSPACE_LIMIT_EXCEEDED",
                    "workspace.blocks exceeds maximum count of " + WorkspaceLimits.MAX_BLOCKS);
        }
        List<Block> blocks = new ArrayList<>(blockList.size());
        for (int i = 0; i < blockList.size(); i++) {
            Map<String, Object> blockMap = WorkspaceSupport.requireObjectMap(
                    blockList.get(i), "WORKSPACE_INVALID_INPUT", "workspace.blocks[" + i + "]");
            WorkspaceSupport.requireAllowedKeys(
                    blockMap, ALLOWED_BLOCK_KEYS, "WORKSPACE_INVALID_INPUT", "workspace.blocks[" + i + "]");
            String id = WorkspaceSupport.requireIdentifier(
                    blockMap.get("id"), WorkspaceLimits.MAX_ID_LENGTH,
                    "WORKSPACE_INVALID_INPUT", "workspace.blocks[" + i + "].id");
            String kind = WorkspaceSupport.requireIdentifier(
                    blockMap.get("kind"), WorkspaceLimits.MAX_KIND_LENGTH,
                    "WORKSPACE_INVALID_INPUT", "workspace.blocks[" + i + "].kind");
            String text = WorkspaceSupport.requireText(
                    blockMap.get("text"), WorkspaceLimits.MAX_BLOCK_TEXT_LENGTH, true, true,
                    "WORKSPACE_INVALID_INPUT", "workspace.blocks[" + i + "].text");
            blocks.add(new Block(id, kind, text));
        }

        Selection selection = parseSelection(map.get("selection"));
        Layout layout = parseLayout(map.get("layout"));
        return new DocumentWorkspace(documentId, revision, title, mode, blocks, selection, layout);
    }

    private static Selection parseSelection(Object raw) {
        if (raw == null) {
            return null;
        }
        Map<String, Object> selMap = WorkspaceSupport.requireObjectMap(
                raw, "WORKSPACE_INVALID_INPUT", "workspace.selection");
        WorkspaceSupport.requireAllowedKeys(
                selMap, ALLOWED_SELECTION_KEYS, "WORKSPACE_INVALID_INPUT", "workspace.selection");
        String blockId = WorkspaceSupport.requireIdentifier(
                selMap.get("blockId"), WorkspaceLimits.MAX_ID_LENGTH,
                "WORKSPACE_RANGE_INVALID", "workspace.selection.blockId");
        int start = WorkspaceSupport.requireIntInRange(
                selMap.get("start"), 0, WorkspaceLimits.MAX_BLOCK_TEXT_LENGTH,
                "WORKSPACE_RANGE_INVALID", "workspace.selection.start");
        int end = WorkspaceSupport.requireIntInRange(
                selMap.get("end"), 0, WorkspaceLimits.MAX_BLOCK_TEXT_LENGTH,
                "WORKSPACE_RANGE_INVALID", "workspace.selection.end");
        String quote = WorkspaceSupport.requireText(
                selMap.get("quote"), WorkspaceLimits.MAX_BLOCK_TEXT_LENGTH, true, true,
                "WORKSPACE_QUOTE_MISMATCH", "workspace.selection.quote");
        return new Selection(blockId, start, end, quote);
    }

    private static Layout parseLayout(Object raw) {
        if (raw == null) {
            return null;
        }
        Map<String, Object> layoutMap = WorkspaceSupport.requireObjectMap(
                raw, "WORKSPACE_INVALID_INPUT", "workspace.layout");
        WorkspaceSupport.requireAllowedKeys(
                layoutMap, ALLOWED_LAYOUT_KEYS, "WORKSPACE_INVALID_INPUT", "workspace.layout");
        String layoutId = WorkspaceSupport.requireIdentifier(
                layoutMap.get("layoutId"), WorkspaceLimits.MAX_ID_LENGTH,
                "WORKSPACE_INVALID_INPUT", "workspace.layout.layoutId");
        int pages = WorkspaceSupport.requireIntInRange(
                layoutMap.get("pages"), 0, WorkspaceLimits.MAX_LAYOUT_PAGES,
                "WORKSPACE_INVALID_INPUT", "workspace.layout.pages");
        Object rawBlocks = layoutMap.get("blocks");
        if (!(rawBlocks instanceof List<?> blockList)) {
            throw new WorkspaceValidationException("WORKSPACE_INVALID_INPUT",
                    "workspace.layout.blocks must be an array");
        }
        if (blockList.size() > WorkspaceLimits.MAX_LAYOUT_BLOCKS) {
            throw new WorkspaceValidationException("WORKSPACE_LIMIT_EXCEEDED",
                    "workspace.layout.blocks exceeds maximum count of " + WorkspaceLimits.MAX_LAYOUT_BLOCKS);
        }
        List<LayoutBlock> layoutBlocks = new ArrayList<>(blockList.size());
        for (int i = 0; i < blockList.size(); i++) {
            Map<String, Object> item = WorkspaceSupport.requireObjectMap(
                    blockList.get(i), "WORKSPACE_INVALID_INPUT", "workspace.layout.blocks[" + i + "]");
            WorkspaceSupport.requireAllowedKeys(
                    item, ALLOWED_LAYOUT_BLOCK_KEYS, "WORKSPACE_INVALID_INPUT", "workspace.layout.blocks[" + i + "]");
            String blockId = WorkspaceSupport.requireIdentifier(
                    item.get("blockId"), WorkspaceLimits.MAX_ID_LENGTH,
                    "WORKSPACE_INVALID_INPUT", "workspace.layout.blocks[" + i + "].blockId");
            int page = WorkspaceSupport.requireIntInRange(
                    item.get("page"), 1, Math.max(1, pages),
                    "WORKSPACE_RANGE_INVALID", "workspace.layout.blocks[" + i + "].page");
            if (pages == 0) {
                throw new WorkspaceValidationException("WORKSPACE_RANGE_INVALID",
                        "workspace.layout.pages must be >= 1 when layout.blocks is non-empty");
            }
            double x = WorkspaceSupport.requireFiniteDoubleInRange(
                    item.get("x"), -WorkspaceLimits.MAX_LAYOUT_COORDINATE, WorkspaceLimits.MAX_LAYOUT_COORDINATE,
                    "WORKSPACE_RANGE_INVALID", "workspace.layout.blocks[" + i + "].x");
            double y = WorkspaceSupport.requireFiniteDoubleInRange(
                    item.get("y"), -WorkspaceLimits.MAX_LAYOUT_COORDINATE, WorkspaceLimits.MAX_LAYOUT_COORDINATE,
                    "WORKSPACE_RANGE_INVALID", "workspace.layout.blocks[" + i + "].y");
            double width = WorkspaceSupport.requireFiniteDoubleInRange(
                    item.get("width"), 0.0D, WorkspaceLimits.MAX_LAYOUT_COORDINATE,
                    "WORKSPACE_RANGE_INVALID", "workspace.layout.blocks[" + i + "].width");
            double height = WorkspaceSupport.requireFiniteDoubleInRange(
                    item.get("height"), 0.0D, WorkspaceLimits.MAX_LAYOUT_COORDINATE,
                    "WORKSPACE_RANGE_INVALID", "workspace.layout.blocks[" + i + "].height");
            layoutBlocks.add(new LayoutBlock(blockId, page, x, y, width, height));
        }
        return new Layout(layoutId, pages, layoutBlocks);
    }

    private static void validateLayout(Layout layout, Map<String, Block> blocksById) {
        WorkspaceSupport.requireIdentifier(
                layout.layoutId(), WorkspaceLimits.MAX_ID_LENGTH,
                "WORKSPACE_INVALID_INPUT", "workspace.layout.layoutId");
        if (layout.pages() < 0 || layout.pages() > WorkspaceLimits.MAX_LAYOUT_PAGES) {
            throw new WorkspaceValidationException("WORKSPACE_RANGE_INVALID",
                    "workspace.layout.pages is out of range");
        }
        if (layout.blocks().size() > WorkspaceLimits.MAX_LAYOUT_BLOCKS) {
            throw new WorkspaceValidationException("WORKSPACE_LIMIT_EXCEEDED",
                    "workspace.layout.blocks exceeds maximum count of " + WorkspaceLimits.MAX_LAYOUT_BLOCKS);
        }
        for (int i = 0; i < layout.blocks().size(); i++) {
            LayoutBlock item = layout.blocks().get(i);
            if (item == null || !blocksById.containsKey(item.blockId())) {
                throw new WorkspaceValidationException("WORKSPACE_RANGE_INVALID",
                        "workspace.layout.blocks[" + i + "].blockId does not exist in workspace.blocks");
            }
            if (layout.pages() < 1 || item.page() < 1 || item.page() > layout.pages()) {
                throw new WorkspaceValidationException("WORKSPACE_RANGE_INVALID",
                        "workspace.layout.blocks[" + i + "].page is out of bounds");
            }
            if (!Double.isFinite(item.x()) || !Double.isFinite(item.y())
                    || !Double.isFinite(item.width()) || !Double.isFinite(item.height())
                    || item.width() < 0.0D || item.height() < 0.0D) {
                throw new WorkspaceValidationException("WORKSPACE_RANGE_INVALID",
                        "workspace.layout.blocks[" + i + "] coordinates are invalid");
            }
        }
    }

    @Override
    public Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>(8);
        map.put("type", TYPE);
        map.put("documentId", documentId);
        map.put("revision", WorkspaceSupport.compactNumber(revision));
        map.put("title", title);
        map.put("mode", mode.wireValue());
        map.put("blocks", blocks.stream().map(Block::toMap).toList());
        if (selection != null) {
            map.put("selection", selection.toMap());
        }
        if (layout != null) {
            map.put("layout", layout.toMap());
        }
        return Map.copyOf(map);
    }
}
