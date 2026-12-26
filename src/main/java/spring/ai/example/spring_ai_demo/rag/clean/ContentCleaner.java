package spring.ai.example.spring_ai_demo.rag.clean;

import org.springframework.stereotype.Component;
import spring.ai.example.spring_ai_demo.rag.model.CleanedContent;
import spring.ai.example.spring_ai_demo.rag.model.RagBlock;
import spring.ai.example.spring_ai_demo.rag.model.RagBlockType;
import spring.ai.example.spring_ai_demo.rag.model.SourceFormat;

import java.util.ArrayList;
import java.util.List;

/**
 * 统一的正文清洗入口：识别格式 → 对应解析器 → 输出规范化 blocks / plainText。
 */
@Component
public class ContentCleaner {

    private final HtmlContentCleaner htmlCleaner = new HtmlContentCleaner();
    private final MarkdownContentCleaner markdownCleaner = new MarkdownContentCleaner();

    public CleanedContent clean(String rawContent) {
        String content = TextNormalizer.stripBom(rawContent);
        SourceFormat format = ContentFormatDetector.detect(content);
        if (content == null || content.isBlank()) {
            return new CleanedContent(format, List.of(), "");
        }
        return switch (format) {
            case HTML -> htmlCleaner.clean(content);
            case MARKDOWN -> markdownCleaner.clean(content);
            case PLAIN_TEXT -> cleanPlainText(content);
        };
    }

    private CleanedContent cleanPlainText(String rawContent) {
        String normalized = TextNormalizer.normalizePlain(rawContent);
        List<RagBlock> blocks = new ArrayList<>();
        if (!normalized.isEmpty()) {
            for (String paragraph : normalized.split("\\n\\s*\\n")) {
                String text = paragraph.strip();
                if (!text.isEmpty()) {
                    blocks.add(new RagBlock(blocks.size(), RagBlockType.PARAGRAPH, text, List.of(), 0));
                }
            }
        }
        return new CleanedContent(SourceFormat.PLAIN_TEXT, blocks, normalized);
    }
}
