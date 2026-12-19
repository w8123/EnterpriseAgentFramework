package com.enterprise.ai.pipeline.step;

import com.enterprise.ai.pipeline.PipelineContext;
import com.enterprise.ai.pipeline.PipelineStep;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.regex.Pattern;

/**
 * 文本清洗 — 去除噪声字符，规范化文本格式。
 */
@Slf4j
@Component
public class TextCleanStep implements PipelineStep {

    /** 零宽字符和不可见控制字符 */
    private static final Pattern INVISIBLE_CHARS = Pattern.compile("[\\u200B-\\u200F\\u2028-\\u202F\\uFEFF\\u00AD]");

    /** 连续空白行（3个以上换行合并为2个） */
    private static final Pattern MULTI_NEWLINES = Pattern.compile("\\n{3,}");

    /** 行内多余空白 */
    private static final Pattern MULTI_SPACES = Pattern.compile("[^\\S\\n]{2,}");

    @Override
    public void process(PipelineContext context) {
        // OCR is part of the Docling provider. TextClean must never try to run a second OCR path.
        String text = clean(context.getRawText());
        context.setCleanedText(text);
        log.debug("TextCleanStep 完成: fileId={}, 清洗后文本长度={}", context.getFileId(), text.length());
    }

    static String clean(String raw) {
        String text = INVISIBLE_CHARS.matcher(raw == null ? "" : raw).replaceAll("");
        text = MULTI_SPACES.matcher(text).replaceAll(" ");
        return MULTI_NEWLINES.matcher(text).replaceAll("\n\n").trim();
    }

    @Override
    public String getName() {
        return "TEXT_CLEAN";
    }
}
