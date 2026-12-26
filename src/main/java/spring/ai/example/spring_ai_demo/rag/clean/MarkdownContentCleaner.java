package spring.ai.example.spring_ai_demo.rag.clean;

import org.commonmark.ext.gfm.tables.TableBlock;
import org.commonmark.ext.gfm.tables.TableCell;
import org.commonmark.ext.gfm.tables.TableRow;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.BlockQuote;
import org.commonmark.node.BulletList;
import org.commonmark.node.Code;
import org.commonmark.node.FencedCodeBlock;
import org.commonmark.node.HardLineBreak;
import org.commonmark.node.Heading;
import org.commonmark.node.HtmlBlock;
import org.commonmark.node.HtmlInline;
import org.commonmark.node.Image;
import org.commonmark.node.IndentedCodeBlock;
import org.commonmark.node.ListItem;
import org.commonmark.node.Node;
import org.commonmark.node.OrderedList;
import org.commonmark.node.Paragraph;
import org.commonmark.node.SoftLineBreak;
import org.commonmark.node.Text;
import org.commonmark.parser.Parser;
import org.jsoup.Jsoup;
import spring.ai.example.spring_ai_demo.rag.model.CleanedContent;
import spring.ai.example.spring_ai_demo.rag.model.RagBlock;
import spring.ai.example.spring_ai_demo.rag.model.RagBlockType;
import spring.ai.example.spring_ai_demo.rag.model.SourceFormat;

import java.util.ArrayList;
import java.util.List;

/**
 * Markdown → 结构化文本块。用 CommonMark AST 而不是正则拆正文，因此代码块里的 #、- 不会被误识别。
 */
public class MarkdownContentCleaner {

    private final Parser parser = Parser.builder()
            .extensions(List.of(TablesExtension.create()))
            .build();

    public CleanedContent clean(String rawMarkdown) {
        Node document = parser.parse(TextNormalizer.stripBom(rawMarkdown));
        CleanState state = new CleanState();
        walkBlocks(document, state);
        List<RagBlock> blocks = List.copyOf(state.blocks);
        return new CleanedContent(SourceFormat.MARKDOWN, blocks,
                HtmlContentCleaner.buildPlainText(blocks));
    }

    private void walkBlocks(Node parent, CleanState state) {
        for (Node node = parent.getFirstChild(); node != null; node = node.getNext()) {
            if (node instanceof Heading heading) {
                handleHeading(heading, state);
            } else if (node instanceof Paragraph paragraph) {
                String text = TextNormalizer.normalizeInline(inlineText(paragraph));
                if (!text.isEmpty()) {
                    addBlock(state, RagBlockType.PARAGRAPH, text, 0);
                }
            } else if (node instanceof FencedCodeBlock fenced) {
                addCode(state, fenced.getLiteral());
            } else if (node instanceof IndentedCodeBlock indented) {
                addCode(state, indented.getLiteral());
            } else if (node instanceof BulletList || node instanceof OrderedList) {
                handleList(node, state);
            } else if (node instanceof BlockQuote quote) {
                String text = TextNormalizer.normalizePlain(blockText(quote));
                if (!text.isEmpty()) {
                    addBlock(state, RagBlockType.QUOTE, text, 0);
                }
            } else if (node instanceof TableBlock table) {
                handleTable(table, state);
            } else if (node instanceof HtmlBlock html) {
                String text = TextNormalizer.normalizeInline(Jsoup.parseBodyFragment(html.getLiteral()).text());
                if (!text.isEmpty()) {
                    addBlock(state, RagBlockType.PARAGRAPH, text, 0);
                }
            } else {
                walkBlocks(node, state);
            }
        }
    }

    private void handleHeading(Heading heading, CleanState state) {
        String text = TextNormalizer.normalizeInline(inlineText(heading));
        if (text.isEmpty()) {
            return;
        }
        int level = heading.getLevel();
        while (!state.headings.isEmpty() && state.headings.get(state.headings.size() - 1).level() >= level) {
            state.headings.remove(state.headings.size() - 1);
        }
        state.headings.add(new HeadingLevel(level, text));
        List<String> path = state.headings.stream().map(HeadingLevel::text).toList();
        state.blocks.add(new RagBlock(state.blocks.size(), RagBlockType.HEADING, text, path, level));
    }

    private void addCode(CleanState state, String literal) {
        String code = TextNormalizer.normalizeCode(literal);
        if (!code.isEmpty()) {
            addBlock(state, RagBlockType.CODE, code, 0);
        }
    }

    private void handleList(Node list, CleanState state) {
        boolean ordered = list instanceof OrderedList;
        int number = ordered ? ((OrderedList) list).getStartNumber() : 1;
        for (Node item = list.getFirstChild(); item != null; item = item.getNext()) {
            if (!(item instanceof ListItem)) {
                continue;
            }
            List<Node> nestedLists = new ArrayList<>();
            String text = listItemText(item, nestedLists);
            if (!text.isEmpty()) {
                String prefix = ordered ? (number++) + ". " : "- ";
                addBlock(state, RagBlockType.LIST_ITEM, prefix + text, 0);
            }
            for (Node nested : nestedLists) {
                handleList(nested, state);
            }
        }
    }

    private String listItemText(Node item, List<Node> nestedLists) {
        StringBuilder text = new StringBuilder();
        for (Node child = item.getFirstChild(); child != null; child = child.getNext()) {
            if (child instanceof BulletList || child instanceof OrderedList) {
                nestedLists.add(child);
            } else if (child instanceof FencedCodeBlock fenced) {
                text.append('\n').append(fenced.getLiteral()).append('\n');
            } else if (child instanceof IndentedCodeBlock indented) {
                text.append('\n').append(indented.getLiteral()).append('\n');
            } else {
                text.append(inlineText(child)).append('\n');
            }
        }
        return TextNormalizer.normalizeInline(text.toString());
    }

    private void handleTable(TableBlock table, CleanState state) {
        List<List<String>> rows = new ArrayList<>();
        collectTableRows(table, rows);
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

    private void collectTableRows(Node node, List<List<String>> rows) {
        for (Node child = node.getFirstChild(); child != null; child = child.getNext()) {
            if (child instanceof TableRow row) {
                List<String> cells = new ArrayList<>();
                for (Node cell = row.getFirstChild(); cell != null; cell = cell.getNext()) {
                    if (cell instanceof TableCell) {
                        cells.add(TextNormalizer.normalizeInline(inlineText(cell)).replace("|", "\\|"));
                    }
                }
                if (!cells.isEmpty()) {
                    rows.add(cells);
                }
            } else {
                collectTableRows(child, rows);
            }
        }
    }

    private void appendTableRow(StringBuilder markdown, List<String> cells, int columns) {
        markdown.append("|");
        for (int c = 0; c < columns; c++) {
            String cell = c < cells.size() ? cells.get(c) : "";
            markdown.append(' ').append(cell).append(" |");
        }
        markdown.append('\n');
    }

    private void addBlock(CleanState state, RagBlockType type, String text, int level) {
        List<String> path = state.headings.stream().map(HeadingLevel::text).toList();
        state.blocks.add(new RagBlock(state.blocks.size(), type, text, path, level));
    }

    private String inlineText(Node node) {
        StringBuilder text = new StringBuilder();
        appendInline(node, text);
        return text.toString();
    }

    private void appendInline(Node parent, StringBuilder text) {
        for (Node node = parent.getFirstChild(); node != null; node = node.getNext()) {
            if (node instanceof Text literal) {
                text.append(literal.getLiteral());
            } else if (node instanceof Code code) {
                text.append(code.getLiteral());
            } else if (node instanceof SoftLineBreak) {
                text.append(' ');
            } else if (node instanceof HardLineBreak) {
                text.append('\n');
            } else if (node instanceof Image image) {
                String alt = TextNormalizer.normalizeInline(inlineText(image));
                if (!alt.isEmpty()) {
                    text.append("[图片: ").append(alt).append(']');
                }
            } else if (node instanceof HtmlInline html) {
                text.append(Jsoup.parseBodyFragment(html.getLiteral()).text());
            } else {
                appendInline(node, text);
            }
        }
    }

    private String blockText(Node parent) {
        StringBuilder text = new StringBuilder();
        appendBlockText(parent, text);
        return text.toString();
    }

    private void appendBlockText(Node parent, StringBuilder text) {
        for (Node node = parent.getFirstChild(); node != null; node = node.getNext()) {
            if (node instanceof Text literal) {
                text.append(literal.getLiteral());
            } else if (node instanceof Code code) {
                text.append(code.getLiteral());
            } else if (node instanceof SoftLineBreak || node instanceof HardLineBreak) {
                text.append('\n');
            } else if (node instanceof Image) {
                text.append(inlineText(node));
            } else {
                boolean block = node instanceof Paragraph || node instanceof Heading
                        || node instanceof ListItem || node instanceof BlockQuote
                        || node instanceof FencedCodeBlock || node instanceof IndentedCodeBlock
                        || node instanceof TableRow || node instanceof TableBlock;
                if (block) {
                    text.append('\n');
                }
                appendBlockText(node, text);
                if (block) {
                    text.append('\n');
                }
            }
        }
    }

    private record HeadingLevel(int level, String text) {
    }

    private static final class CleanState {
        private final List<RagBlock> blocks = new ArrayList<>();
        private final List<HeadingLevel> headings = new ArrayList<>();
    }
}
