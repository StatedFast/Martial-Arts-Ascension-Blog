package spring.ai.example.spring_ai_demo.rag.clean;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import spring.ai.example.spring_ai_demo.rag.model.CleanedContent;
import spring.ai.example.spring_ai_demo.rag.model.RagBlock;
import spring.ai.example.spring_ai_demo.rag.model.RagBlockType;
import spring.ai.example.spring_ai_demo.rag.model.SourceFormat;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * HTML → 结构化文本块。
 *
 * <p>不直接对整段 HTML 调 text()：那样会丢掉标题层级、列表项边界和代码缩进。
 * 这里按 DOM 结构遍历，产出 HEADING / PARAGRAPH / LIST_ITEM / CODE / TABLE / QUOTE。
 */
public class HtmlContentCleaner {

    private static final String DROP_SELECTOR = String.join(",",
            "script", "style", "noscript", "template", "nav", "footer", "header", "aside",
            "form", "button", "input", "select", "textarea", "iframe", "svg", "canvas",
            "object", "embed", "[hidden]", "[aria-hidden=true]");

    private static final Set<String> BLOCK_TAGS = Set.of(
            "p", "h1", "h2", "h3", "h4", "h5", "h6", "ul", "ol", "li", "pre", "table",
            "blockquote", "div", "section", "article", "main", "figure", "figcaption", "hr");

    public CleanedContent clean(String rawHtml) {
        Document document = Jsoup.parseBodyFragment(TextNormalizer.stripBom(rawHtml));
        document.select(DROP_SELECTOR).remove();
        Element root = document.body();
        CleanState state = new CleanState();
        walkContainer(root, state);
        List<RagBlock> blocks = List.copyOf(state.blocks);
        return new CleanedContent(SourceFormat.HTML, blocks, buildPlainText(blocks));
    }

    static String buildPlainText(List<RagBlock> blocks) {
        StringBuilder text = new StringBuilder();
        for (RagBlock block : blocks) {
            if (block.text().isBlank()) {
                continue;
            }
            if (!text.isEmpty()) {
                text.append("\n\n");
            }
            text.append(block.text());
        }
        return text.toString();
    }

    private void walkContainer(Element container, CleanState state) {
        List<Node> inlineBuffer = new ArrayList<>();
        for (Node node : container.childNodes()) {
            if (node instanceof Element element && isBlock(element)) {
                flushInline(inlineBuffer, state);
                handleBlock(element, state);
            } else {
                inlineBuffer.add(node);
            }
        }
        flushInline(inlineBuffer, state);
    }

    private void flushInline(List<Node> nodes, CleanState state) {
        if (nodes.isEmpty()) {
            return;
        }
        StringBuilder raw = new StringBuilder();
        for (Node node : nodes) {
            raw.append(inlineText(node));
        }
        String text = TextNormalizer.normalizeInline(raw.toString());
        nodes.clear();
        if (!text.isEmpty()) {
            addBlock(state, RagBlockType.PARAGRAPH, text, 0);
        }
    }

    private void handleBlock(Element element, CleanState state) {
        String tag = element.tagName();
        if (tag.length() == 2 && tag.charAt(0) == 'h' && Character.isDigit(tag.charAt(1))) {
            int level = tag.charAt(1) - '0';
            if (level >= 1 && level <= 6) {
                handleHeading(element, level, state);
                return;
            }
        }
        switch (tag) {
            case "pre" -> handleCode(element, state);
            case "table" -> handleTable(element, state);
            case "ul", "ol" -> handleList(element, state);
            case "blockquote" -> handleQuote(element, state);
            case "p", "figcaption" -> {
                String text = TextNormalizer.normalizeInline(inlineText(element));
                if (!text.isEmpty()) {
                    addBlock(state, RagBlockType.PARAGRAPH, text, 0);
                }
            }
            case "div", "section", "article", "main", "figure", "li" ->
                    walkContainer(element, state);
            default -> {
                // hr 等非内容节点直接忽略；未知块容器继续向下找内容。
            }
        }
    }

    private void handleHeading(Element element, int level, CleanState state) {
        String text = TextNormalizer.normalizeInline(inlineText(element));
        if (text.isEmpty()) {
            return;
        }
        while (!state.headings.isEmpty() && state.headings.get(state.headings.size() - 1).level() >= level) {
            state.headings.remove(state.headings.size() - 1);
        }
        state.headings.add(new Heading(level, text));
        List<String> path = state.headings.stream().map(Heading::text).toList();
        state.blocks.add(new RagBlock(state.blocks.size(), RagBlockType.HEADING, text, path, level));
    }

    private void handleCode(Element element, CleanState state) {
        String code = TextNormalizer.normalizeCode(element.wholeText());
        if (!code.isEmpty()) {
            addBlock(state, RagBlockType.CODE, code, 0);
        }
    }

    private void handleTable(Element table, CleanState state) {
        List<List<String>> rows = new ArrayList<>();
        for (Element row : table.select("tr")) {
            List<String> cells = new ArrayList<>();
            for (Element cell : row.children()) {
                if (!cell.tagName().equals("td") && !cell.tagName().equals("th")) {
                    continue;
                }
                String text = TextNormalizer.normalizeInline(inlineText(cell))
                        .replace("|", "\\|");
                cells.add(text);
            }
            if (!cells.isEmpty()) {
                rows.add(cells);
            }
        }
        if (rows.isEmpty()) {
            return;
        }
        int columns = rows.stream().mapToInt(List::size).max().orElse(0);
        StringBuilder markdown = new StringBuilder();
        appendTableRow(markdown, rows.get(0), columns);
        markdown.append("|");
        for (int i = 0; i < columns; i++) {
            markdown.append(" --- |");
        }
        for (int r = 1; r < rows.size(); r++) {
            appendTableRow(markdown, rows.get(r), columns);
        }
        addBlock(state, RagBlockType.TABLE, markdown.toString().stripTrailing(), 0);
    }

    private void appendTableRow(StringBuilder markdown, List<String> cells, int columns) {
        markdown.append("|");
        for (int c = 0; c < columns; c++) {
            String cell = c < cells.size() ? cells.get(c) : "";
            markdown.append(' ').append(cell).append(" |");
        }
        markdown.append('\n');
    }

    private void handleList(Element list, CleanState state) {
        boolean ordered = list.tagName().equals("ol");
        int number = parseStart(list);
        for (Element item : list.children()) {
            if (!item.tagName().equals("li")) {
                continue;
            }
            List<Element> nestedLists = new ArrayList<>();
            StringBuilder content = new StringBuilder();
            collectListItemContent(item, content, nestedLists);
            String text = TextNormalizer.normalizeInline(content.toString());
            if (!text.isEmpty()) {
                String prefix = ordered ? (number++) + ". " : "- ";
                addBlock(state, RagBlockType.LIST_ITEM, prefix + text, 0);
            }
            for (Element nested : nestedLists) {
                handleList(nested, state);
            }
        }
    }

    private int parseStart(Element list) {
        try {
            return Integer.parseInt(list.attr("start"));
        } catch (NumberFormatException ignored) {
            return 1;
        }
    }

    private void collectListItemContent(Node node, StringBuilder content, List<Element> nestedLists) {
        if (node instanceof TextNode textNode) {
            content.append(textNode.getWholeText());
            return;
        }
        if (!(node instanceof Element element)) {
            return;
        }
        String tag = element.tagName();
        if (tag.equals("ul") || tag.equals("ol")) {
            nestedLists.add(element);
            return;
        }
        if (isBlock(element)) {
            content.append(inlineText(element)).append('\n');
        } else {
            content.append(inlineText(element));
        }
    }

    private void handleQuote(Element quote, CleanState state) {
        String text = TextNormalizer.normalizePlain(collectBlockText(quote));
        if (!text.isEmpty()) {
            addBlock(state, RagBlockType.QUOTE, text, 0);
        }
    }

    private String collectBlockText(Element element) {
        StringBuilder text = new StringBuilder();
        for (Node node : element.childNodes()) {
            if (node instanceof TextNode textNode) {
                text.append(textNode.getWholeText());
            } else if (node instanceof Element child) {
                if (child.tagName().equals("br")) {
                    text.append('\n');
                } else {
                    boolean block = isBlock(child);
                    if (block) {
                        text.append('\n');
                    }
                    text.append(child.tagName().equals("img") ? imageText(child) : collectBlockText(child));
                    if (block) {
                        text.append('\n');
                    }
                }
            }
        }
        return text.toString();
    }

    private void addBlock(CleanState state, RagBlockType type, String text, int level) {
        List<String> path = state.headings.stream().map(Heading::text).toList();
        state.blocks.add(new RagBlock(state.blocks.size(), type, text, path, level));
    }

    private boolean isBlock(Element element) {
        return BLOCK_TAGS.contains(element.tagName());
    }

    private String inlineText(Element element) {
        StringBuilder text = new StringBuilder();
        for (Node node : element.childNodes()) {
            text.append(inlineText(node));
        }
        return text.toString();
    }

    private String inlineText(Node node) {
        if (node instanceof TextNode textNode) {
            return textNode.getWholeText();
        }
        if (!(node instanceof Element element)) {
            return "";
        }
        String tag = element.tagName();
        if (tag.equals("script") || tag.equals("style")) {
            return "";
        }
        if (tag.equals("br")) {
            return " ";
        }
        if (tag.equals("img")) {
            return imageText(element);
        }
        return inlineText(element);
    }

    private String imageText(Element image) {
        String alt = TextNormalizer.normalizeInline(image.attr("alt"));
        return alt.isEmpty() ? "" : "[图片: " + alt + "]";
    }

    private record Heading(int level, String text) {
    }

    private static final class CleanState {
        private final List<RagBlock> blocks = new ArrayList<>();
        private final List<Heading> headings = new ArrayList<>();
    }
}
