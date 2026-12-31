package com.enterprise.ai.pipeline.step;

import com.enterprise.ai.pipeline.PipelineContext;
import com.enterprise.ai.pipeline.PipelineException;
import com.enterprise.ai.pipeline.PipelineStep;
import com.enterprise.ai.pipeline.chunk.ChunkStrategy;
import com.enterprise.ai.pipeline.chunk.ChunkStrategyFactory;
import com.enterprise.ai.pipeline.document.DocumentChunkSource;
import com.enterprise.ai.pipeline.document.DocumentSourceLocator;
import com.enterprise.ai.pipeline.document.ParsedDocumentElement;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 步骤四：文本切分 — 根据策略将清洗后的文本切分为多个 chunk。
 *
 * <p>通过 {@link ChunkStrategyFactory} 根据 context 中的 chunkStrategy 名称
 * 动态选择切分策略（fixed_length / paragraph / semantic）。</p>
 *
 * <p>切分参数从 context 中读取：
 * <ul>
 *   <li>{@code chunkStrategy} — 策略名称</li>
 *   <li>{@code chunkSize} — 每个 chunk 的目标大小（字符数）</li>
 *   <li>{@code chunkOverlap} — 相邻 chunk 的重叠字符数</li>
 * </ul></p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ChunkStep implements PipelineStep {

    private static final Set<String> NON_MERGEABLE_TYPES = Set.of("TABLE", "PICTURE", "CSV");
    private static final Pattern MARKDOWN_TABLE_SEPARATOR = Pattern.compile("^\\s*\\|?[\\s:-]+\\|[\\s|:-]*$");

    private final ChunkStrategyFactory strategyFactory;

    @Override
    public void process(PipelineContext context) {
        String text = context.getCleanedText();
        if (text == null || text.isEmpty()) {
            throw new PipelineException(getName(), context.getFileId(), "清洗后文本为空，无法切分");
        }

        ChunkStrategy strategy = strategyFactory.getStrategy(context.getChunkStrategy());
        List<String> chunks = new ArrayList<>();
        List<DocumentChunkSource> sources = new ArrayList<>();

        List<ParsedDocumentElement> elements = context.getParsedDocument() == null
                ? List.of() : context.getParsedDocument().getElements();
        if (elements != null && !elements.isEmpty()) {
            sectionGroups(elements.stream()
                    .filter(element -> element.getText() != null && !element.getText().isBlank())
                    .sorted(Comparator.comparingInt(ParsedDocumentElement::getOrder))
                    .toList())
                    .forEach(element -> appendElementChunks(strategy, context, chunks, sources, element));
        }
        if (chunks.isEmpty()) {
            List<String> fallbackChunks = strategy.split(text, context.getChunkSize(), context.getChunkOverlap());
            chunks.addAll(fallbackChunks);
            for (int index = 0; index < fallbackChunks.size(); index++) {
                sources.add(DocumentChunkSource.builder().elementType("TEXT").build());
            }
        }

        if (chunks.isEmpty()) {
            throw new PipelineException(getName(), context.getFileId(), "切分结果为空");
        }

        context.setChunks(chunks);
        context.setChunkSources(sources);
        log.debug("ChunkStep 完成: fileId={}, 策略={}, chunk数量={}",
                context.getFileId(), context.getChunkStrategy(), chunks.size());
    }

    @Override
    public String getName() {
        return "CHUNK";
    }

    /**
     * Consecutive text elements under the same heading become one unit, so a section is split
     * by length only when it exceeds the chunk size; tables and pictures stay on their own.
     */
    public static List<ParsedDocumentElement> sectionGroups(List<ParsedDocumentElement> ordered) {
        List<ParsedDocumentElement> groups = new ArrayList<>();
        ParsedDocumentElement current = null;
        for (ParsedDocumentElement element : ordered) {
            if (current != null && mergeable(current) && mergeable(element)
                    && Objects.equals(current.getSectionPath(), element.getSectionPath())) {
                current = ParsedDocumentElement.builder()
                        .order(current.getOrder())
                        .type(current.getType())
                        .text(current.getText() + "\n" + element.getText())
                        .sectionPath(current.getSectionPath())
                        .sourceLocator(spanning(current.getSourceLocator(), element.getSourceLocator()))
                        .metadata(current.getMetadata())
                        .build();
                groups.set(groups.size() - 1, current);
                continue;
            }
            current = element;
            groups.add(element);
        }
        return groups;
    }

    private static boolean mergeable(ParsedDocumentElement element) {
        return element.getSectionPath() != null && !element.getSectionPath().isBlank()
                && !NON_MERGEABLE_TYPES.contains(String.valueOf(element.getType()).toUpperCase(Locale.ROOT));
    }

    private static DocumentSourceLocator spanning(DocumentSourceLocator first, DocumentSourceLocator last) {
        if (first == null || last == null) {
            return first;
        }
        return DocumentSourceLocator.builder()
                .pageStart(first.getPageStart())
                .pageEnd(last.getPageEnd() != null ? last.getPageEnd() : first.getPageEnd())
                .lineStart(first.getLineStart())
                .lineEnd(last.getLineEnd() != null ? last.getLineEnd() : first.getLineEnd())
                .build();
    }

    private static void appendElementChunks(ChunkStrategy strategy, PipelineContext context,
                                            List<String> chunks, List<DocumentChunkSource> sources,
                                            ParsedDocumentElement element) {
        String normalizedType = element.getType() == null ? null : element.getType().toUpperCase(Locale.ROOT);
        // Preserve significant table whitespace and the original parser locator.
        String text = normalizedType != null && NON_MERGEABLE_TYPES.contains(normalizedType)
                ? element.getText() : TextCleanStep.clean(element.getText());
        if (text == null || text.isBlank()) return;
        List<String> elementChunks = ("TABLE".equals(normalizedType) || "CSV".equals(normalizedType))
                ? splitStructuredTable(text, normalizedType, strategy, context.getChunkSize(), context.getChunkOverlap())
                : strategy.split(text, context.getChunkSize(), context.getChunkOverlap());
        for (String elementChunk : elementChunks) {
            if (elementChunk == null || elementChunk.isBlank()) {
                continue;
            }
            chunks.add(elementChunk);
            sources.add(DocumentChunkSource.builder()
                    .elementType(element.getType())
                    .sectionPath(element.getSectionPath())
                    .sourceLocator(element.getSourceLocator())
                    .build());
        }
    }

    /**
     * Splits oversized Markdown tables or CSV blocks on row boundaries and repeats the table header
     * on every continuation chunk so retrieved rows retain their column semantics.
     */
    public static List<String> splitStructuredTable(String text, String normalizedType,
                                                    ChunkStrategy fallbackStrategy,
                                                    int chunkSize, int chunkOverlap) {
        int effectiveSize = Math.max(chunkSize, 1);
        if (text.length() <= effectiveSize) {
            return List.of(text);
        }
        String[] lines = text.split("\\r?\\n");
        if (lines.length < 3) {
            return fallbackStrategy.split(text, chunkSize, chunkOverlap);
        }
        String header = null;
        int dataStartIndex = 0;
        if ("TABLE".equals(normalizedType)
                && lines[0].contains("|")
                && MARKDOWN_TABLE_SEPARATOR.matcher(lines[1]).matches()) {
            header = lines[0] + "\n" + lines[1];
            dataStartIndex = 2;
        } else if ("CSV".equals(normalizedType) && !lines[0].isBlank()) {
            header = lines[0];
            dataStartIndex = 1;
        }
        if (header == null || dataStartIndex >= lines.length || header.length() + 16 >= effectiveSize) {
            return fallbackStrategy.split(text, chunkSize, chunkOverlap);
        }

        List<String> result = new ArrayList<>();
        StringBuilder current = new StringBuilder(header);
        int rowsInCurrent = 0;
        int rowBudget = Math.max(1, effectiveSize - header.length() - 1);

        for (int i = dataStartIndex; i < lines.length; i++) {
            String row = lines[i];
            if (row == null || row.isBlank()) {
                continue;
            }
            if (row.length() > rowBudget) {
                if (rowsInCurrent > 0) {
                    result.add(current.toString());
                    current.setLength(0);
                    current.append(header);
                    rowsInCurrent = 0;
                }
                int rowOverlap = Math.min(Math.max(0, chunkOverlap), Math.max(0, rowBudget - 1));
                for (String piece : fallbackStrategy.split(row, rowBudget, rowOverlap)) {
                    if (piece != null && !piece.isBlank()) {
                        result.add(header + "\n" + piece);
                    }
                }
                continue;
            }
            if (current.length() + 1 + row.length() > effectiveSize && rowsInCurrent > 0) {
                result.add(current.toString());
                current.setLength(0);
                current.append(header);
                rowsInCurrent = 0;
            }
            current.append('\n').append(row);
            rowsInCurrent++;
        }
        if (rowsInCurrent > 0) {
            result.add(current.toString());
        }
        return result.isEmpty() ? fallbackStrategy.split(text, chunkSize, chunkOverlap) : result;
    }
}
