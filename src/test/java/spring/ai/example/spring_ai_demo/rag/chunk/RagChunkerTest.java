package spring.ai.example.spring_ai_demo.rag.chunk;

import org.junit.jupiter.api.Test;
import spring.ai.example.spring_ai_demo.rag.config.RagChunkingProperties;
import spring.ai.example.spring_ai_demo.rag.model.RagBlock;
import spring.ai.example.spring_ai_demo.rag.model.RagBlockType;
import spring.ai.example.spring_ai_demo.rag.model.RagChunk;
import spring.ai.example.spring_ai_demo.rag.model.RagDocument;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RagChunkerTest {

    private final RagChunker chunker = new RagChunker(properties(120, 90, 20));

    @Test
    void shouldKeepHeadingPathsSeparateAndOverlapAtBoundary() {
        String s1 = "甲".repeat(30) + "。";
        String s2 = "乙".repeat(30) + "。";
        String s3 = "丙".repeat(30) + "。";
        String s4 = "丁".repeat(30) + "。";
        RagDocument document = document(
                new RagBlock(0, RagBlockType.HEADING, "第一节", List.of("第一节"), 1),
                new RagBlock(1, RagBlockType.PARAGRAPH, s1 + s2 + s3 + s4, List.of("第一节"), 0),
                new RagBlock(2, RagBlockType.HEADING, "第二节", List.of("第二节"), 1),
                new RagBlock(3, RagBlockType.PARAGRAPH, "第二节独有内容。", List.of("第二节"), 0)
        );

        List<RagChunk> chunks = chunker.chunk(document);

        assertThat(chunks).hasSize(3);
        assertThat(chunks).extracting(RagChunk::chunkIndex).containsExactly(0, 1, 2);
        assertThat(chunks).allSatisfy(chunk -> {
            assertThat(chunk.text().length()).isLessThanOrEqualTo(120);
            assertThat(chunk.charCount()).isEqualTo(chunk.text().length());
            assertThat(chunk.contentHash()).hasSize(64);
            assertThat(chunk.embeddingText()).contains("测试文章", chunk.text());
        });
        assertThat(chunks.get(0).headingPath()).containsExactly("第一节");
        assertThat(chunks.get(1).headingPath()).containsExactly("第一节");
        assertThat(chunks.get(2).headingPath()).containsExactly("第二节");
        assertThat(chunks.get(0).text()).doesNotContain("第二节独有内容");
        assertThat(chunks.get(1).text()).startsWith(
                chunks.get(0).text().substring(chunks.get(0).text().length() - 20));
        assertThat(chunks.get(1).text()).endsWith(s4);
        assertThat(chunks.get(2).text()).contains("第二节独有内容");
        assertThat(chunks.get(0).contentHash()).isNotEqualTo(chunks.get(1).contentHash());
    }

    @Test
    void shouldSplitOversizeCodeLinesByLinesAndRespectHardLimit() {
        String longLine = "x".repeat(250);
        RagDocument document = document(
                new RagBlock(0, RagBlockType.CODE, longLine + "\nint answer = 42;", List.of("代码"), 0)
        );

        List<RagChunk> chunks = chunker.chunk(document);

        assertThat(chunks).isNotEmpty();
        assertThat(chunks).allSatisfy(chunk -> assertThat(chunk.text().length()).isLessThanOrEqualTo(120));
        assertThat(chunks).anySatisfy(chunk -> assertThat(chunk.text()).contains("int answer = 42;"));
        assertThat(chunks.get(0).headingPath()).containsExactly("代码");
    }

    @Test
    void shouldFallbackToPlainTextWhenThereAreNoUsableBlocks() {
        RagDocument document = RagDocument.builder()
                .title("无 blocks")
                .blocks(List.of())
                .plainText("只有正文。")
                .build();

        List<RagChunk> chunks = chunker.chunk(document);

        assertThat(chunks).singleElement().satisfies(chunk -> {
            assertThat(chunk.text()).isEqualTo("只有正文。");
            assertThat(chunk.headingPath()).isEmpty();
        });
    }

    @Test
    void emptyDocumentShouldProduceNoChunks() {
        RagDocument document = RagDocument.builder().title("空").blocks(List.of()).plainText(" ").build();

        assertThat(chunker.chunk(document)).isEmpty();
    }

    private RagDocument document(RagBlock... blocks) {
        return RagDocument.builder()
                .title("测试文章")
                .blocks(List.of(blocks))
                .plainText("")
                .build();
    }

    private RagChunkingProperties properties(int max, int target, int overlap) {
        RagChunkingProperties properties = new RagChunkingProperties();
        properties.setMaxSize(max);
        properties.setTargetSize(target);
        properties.setOverlap(overlap);
        return properties;
    }
}
