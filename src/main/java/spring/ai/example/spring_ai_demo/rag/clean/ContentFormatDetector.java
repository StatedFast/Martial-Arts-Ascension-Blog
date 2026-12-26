package spring.ai.example.spring_ai_demo.rag.clean;

import spring.ai.example.spring_ai_demo.rag.model.SourceFormat;

import java.util.regex.Pattern;

/**
 * 轻量格式识别。
 *
 * <p>博客历史正文是纯文本，编辑器新内容可能是 HTML，也允许 Markdown 导入。
 * 检测只决定走哪条解析器；不把“正文里出现一个 < 符号”误判成 HTML。
 */
public final class ContentFormatDetector {

    private static final Pattern FENCED_CODE = Pattern.compile("(?m)^ {0,3}(```|~~~)");
    private static final Pattern ATX_HEADING = Pattern.compile("(?m)^ {0,3}#{1,6}[ \\t]+\\S");
    private static final Pattern MD_LIST = Pattern.compile("(?m)^ {0,3}(?:[-*+] |\\d+[.)] )\\S");
    private static final Pattern MD_QUOTE = Pattern.compile("(?m)^ {0,3}> ");
    private static final Pattern MD_TABLE = Pattern.compile(
            "(?m)^ {0,3}\\|?[ \\t]*:?-{3,}:?[ \\t]*(?:\\|[ \\t]*:?-{3,}:?[ \\t]*)+\\|?[ \\t]*$");
    private static final Pattern MD_LINK_OR_IMAGE = Pattern.compile("!?\\[[^\\]\\n]+\\]\\([^)\\n]+\\)");
    private static final Pattern MD_EMPHASIS = Pattern.compile("(\\*\\*|__)[^\\n]+?(\\*\\*|__)");

    private static final Pattern HTML_BLOCK = Pattern.compile(
            "(?is)<(article|section|main|div|p|h[1-6]|ul|ol|pre|table|blockquote|figure)\\b[^>]*>"
                    + ".*?</(article|section|main|div|p|h[1-6]|ul|ol|pre|table|blockquote|figure)\\s*>");
    private static final Pattern HTML_BLOCK_START = Pattern.compile(
            "(?is)^<(article|section|main|div|p|h[1-6]|ul|ol|pre|table|blockquote|figure)\\b[^>]*>");

    private ContentFormatDetector() {
    }

    public static SourceFormat detect(String rawContent) {
        String content = TextNormalizer.stripBom(rawContent).stripLeading();
        if (content.isEmpty()) {
            return SourceFormat.PLAIN_TEXT;
        }
        if (hasMarkdownSignals(content)) {
            return SourceFormat.MARKDOWN;
        }
        if (HTML_BLOCK.matcher(content).find() || HTML_BLOCK_START.matcher(content).find()) {
            return SourceFormat.HTML;
        }
        return SourceFormat.PLAIN_TEXT;
    }

    private static boolean hasMarkdownSignals(String content) {
        return FENCED_CODE.matcher(content).find()
                || ATX_HEADING.matcher(content).find()
                || MD_LIST.matcher(content).find()
                || MD_QUOTE.matcher(content).find()
                || MD_TABLE.matcher(content).find()
                || MD_LINK_OR_IMAGE.matcher(content).find()
                || MD_EMPHASIS.matcher(content).find();
    }
}
