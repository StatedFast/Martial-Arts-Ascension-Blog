package spring.ai.example.spring_ai_demo.rag.clean;

import org.junit.jupiter.api.Test;
import spring.ai.example.spring_ai_demo.rag.model.CleanedContent;
import spring.ai.example.spring_ai_demo.rag.model.RagBlock;
import spring.ai.example.spring_ai_demo.rag.model.RagBlockType;
import spring.ai.example.spring_ai_demo.rag.model.SourceFormat;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ContentCleanerTest {

    private final ContentCleaner cleaner = new ContentCleaner();

    @Test
    void shouldCleanHtmlIntoStructuredBlocksAndDropNoise() {
        String html = """
                <article>
                  <h1>文章标题</h1>
                  <script>alert('x')</script>
                  <p>第一段 <strong>重点</strong> <img src="x.png" alt="示意图"> </p>
                  <nav>导航噪音</nav>
                  <h2>小节</h2>
                  <ul><li>要点一</li><li>要点二</li></ul>
                  <pre><code>int x = 1;
                    if (x &gt; 0) {
                      x++;
                    }</code></pre>
                  <table><tr><th>名称</th><th>值</th></tr><tr><td>a|b</td><td>1</td></tr></table>
                  <blockquote><p>被引用的内容</p></blockquote>
                </article>
                """;

        CleanedContent result = cleaner.clean(html);

        assertThat(result.format()).isEqualTo(SourceFormat.HTML);
        assertThat(result.blocks()).extracting(RagBlock::type).containsExactly(
                RagBlockType.HEADING, RagBlockType.PARAGRAPH, RagBlockType.HEADING,
                RagBlockType.LIST_ITEM, RagBlockType.LIST_ITEM, RagBlockType.CODE,
                RagBlockType.TABLE, RagBlockType.QUOTE);
        List<RagBlock> blocks = result.blocks();
        assertThat(blocks.get(0).headingPath()).containsExactly("文章标题");
        assertThat(blocks.get(1).text()).isEqualTo("第一段 重点 [图片: 示意图]");
        assertThat(blocks.get(1).headingPath()).containsExactly("文章标题");
        assertThat(blocks.get(2).headingPath()).containsExactly("文章标题", "小节");
        assertThat(blocks.get(3).text()).isEqualTo("- 要点一");
        assertThat(blocks.get(4).text()).isEqualTo("- 要点二");
        assertThat(blocks.get(5).text()).contains("int x = 1;").contains("    x++;");
        assertThat(blocks.get(6).text()).contains("| 名称 | 值 |").contains("a\\|b");
        assertThat(blocks.get(7).text()).isEqualTo("被引用的内容");
        assertThat(result.plainText()).doesNotContain("alert", "导航噪音");
    }

    @Test
    void shouldUseMarkdownAstSoCodeDoesNotBecomeHeadingsOrLists() {
        String markdown = """
                # 文章标题

                这是 **加粗** 和 `inline code`。

                ## 代码示例

                ```java
                # 这不是标题
                int x = 1;
                ```

                - 项 A
                  - 嵌套 B
                1. 第一
                2. 第二

                > 引用一行

                | 名称 | 值 |
                | --- | --- |
                | alpha | 1 |
                """;

        CleanedContent result = cleaner.clean(markdown);

        assertThat(result.format()).isEqualTo(SourceFormat.MARKDOWN);
        assertThat(result.blocks()).extracting(RagBlock::type).containsExactly(
                RagBlockType.HEADING, RagBlockType.PARAGRAPH, RagBlockType.HEADING,
                RagBlockType.CODE, RagBlockType.LIST_ITEM, RagBlockType.LIST_ITEM,
                RagBlockType.LIST_ITEM, RagBlockType.LIST_ITEM, RagBlockType.QUOTE, RagBlockType.TABLE);
        List<RagBlock> blocks = result.blocks();
        assertThat(blocks.get(1).text()).isEqualTo("这是 加粗 和 inline code。");
        assertThat(blocks.get(2).headingPath()).containsExactly("文章标题", "代码示例");
        assertThat(blocks.get(3).text()).isEqualTo("# 这不是标题\nint x = 1;");
        assertThat(blocks.get(4).text()).isEqualTo("- 项 A");
        assertThat(blocks.get(5).text()).isEqualTo("- 嵌套 B");
        assertThat(blocks.get(6).text()).isEqualTo("1. 第一");
        assertThat(blocks.get(7).text()).isEqualTo("2. 第二");
        assertThat(blocks.get(9).text()).contains("| 名称 | 值 |").contains("| alpha | 1 |");
        assertThat(blocks).allSatisfy(block -> {
            assertThat(block.ordinal()).isBetween(0, blocks.size() - 1);
        });
    }

    @Test
    void shouldPreserveParagraphBreaksForLegacyPlainText() {
        CleanedContent result = cleaner.clean("\uFEFF第一段\r\n仍然第一段\r\n\r\n\r\n第二段  ");

        assertThat(result.format()).isEqualTo(SourceFormat.PLAIN_TEXT);
        assertThat(result.blocks()).extracting(RagBlock::text)
                .containsExactly("第一段\n仍然第一段", "第二段");
        assertThat(result.blocks()).extracting(RagBlock::ordinal).containsExactly(0, 1);
    }

    @Test
    void shouldReturnNoBlocksForBlankContent() {
        assertThat(cleaner.clean(null).blocks()).isEmpty();
        assertThat(cleaner.clean(" \n\t ").plainText()).isEmpty();
    }

    @Test
    void shouldDetectFormatSignalsAndNormalizeText() {
        assertThat(ContentFormatDetector.detect("普通文本，没有格式标记。")).isEqualTo(SourceFormat.PLAIN_TEXT);
        assertThat(ContentFormatDetector.detect("## 标题\n\n- 点\n- 另一个")).isEqualTo(SourceFormat.MARKDOWN);
        assertThat(ContentFormatDetector.detect("<p>段落</p>")).isEqualTo(SourceFormat.HTML);
        assertThat(TextNormalizer.normalizeInline("  a\u00A0 b \u200B c  ")).isEqualTo("a b c");
    }
}
