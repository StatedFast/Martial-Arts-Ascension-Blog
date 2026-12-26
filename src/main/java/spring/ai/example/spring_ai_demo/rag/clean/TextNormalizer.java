package spring.ai.example.spring_ai_demo.rag.clean;

import java.util.regex.Pattern;

/**
 * 文本归一化工具。区分“行内/段落文本”和“代码文本”，避免把代码缩进和换行压平。
 */
public final class TextNormalizer {

    private static final Pattern INLINE_WHITESPACE =
            Pattern.compile("[\\s\\u00A0\\u3000]+");
    private static final Pattern CODE_TRAILING_WHITESPACE =
            Pattern.compile("[ \\t]+(?=\\n)");
    private static final Pattern CODE_MANY_BLANK_LINES =
            Pattern.compile("\\n{3,}");
    private static final Pattern SUMMARY_TAG =
            Pattern.compile("(?s)<[^>]+>");

    private TextNormalizer() {
    }

    public static String stripBom(String value) {
        if (value == null) {
            return "";
        }
        return value.startsWith("\uFEFF") ? value.substring(1) : value;
    }

    /** 标题、段落、列表项、表格单元格用：所有空白折叠成一个空格。 */
    public static String normalizeInline(String value) {
        if (value == null) {
            return "";
        }
        String normalized = stripBom(value)
                .replace("\uFEFF", "")
                .replace("\u200B", "")
                .replace("\u200C", "")
                .replace("\u200D", "")
                .replace("\u00A0", " ")
                .replace("\u3000", " ");
        return INLINE_WHITESPACE.matcher(normalized).replaceAll(" ").strip();
    }

    /** 纯文本正文用：保留段落之间的空行，只规整换行和行尾无效空白。 */
    public static String normalizePlain(String value) {
        if (value == null) {
            return "";
        }
        String normalized = stripBom(value)
                .replace("\uFEFF", "")
                .replace("\u200B", "")
                .replace("\u00A0", " ")
                .replace("\u3000", " ")
                .replace("\r\n", "\n")
                .replace('\r', '\n');
        normalized = CODE_TRAILING_WHITESPACE.matcher(normalized).replaceAll("");
        normalized = normalized.replaceAll("(?m)^[ \\t]+$", "");
        normalized = CODE_MANY_BLANK_LINES.matcher(normalized).replaceAll("\n\n");
        return normalized.trim();
    }

    /** 代码块用：保留缩进和内部空行，只去掉尾随空格及首尾空行。 */
    public static String normalizeCode(String value) {
        if (value == null) {
            return "";
        }
        String normalized = stripBom(value)
                .replace("\uFEFF", "")
                .replace("\r\n", "\n")
                .replace('\r', '\n');
        normalized = CODE_TRAILING_WHITESPACE.matcher(normalized).replaceAll("");
        normalized = normalized.replaceAll("^\\n+", "").replaceAll("\\n+$", "");
        return normalized;
    }

    public static String normalizeSummary(String value) {
        if (value == null) {
            return "";
        }
        String withoutTags = SUMMARY_TAG.matcher(value).replaceAll(" ");
        return truncate(normalizeInline(withoutTags), 500);
    }

    public static String truncate(String value, int maxChars) {
        if (value == null) {
            return "";
        }
        if (value.length() <= maxChars) {
            return value;
        }
        if (maxChars <= 1) {
            return "";
        }
        String cut = value.substring(0, maxChars - 1);
        if (!cut.isEmpty() && Character.isHighSurrogate(cut.charAt(cut.length() - 1))) {
            cut = cut.substring(0, cut.length() - 1);
        }
        return cut + "…";
    }
}
