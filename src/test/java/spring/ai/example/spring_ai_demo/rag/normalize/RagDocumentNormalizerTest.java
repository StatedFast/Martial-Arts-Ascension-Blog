package spring.ai.example.spring_ai_demo.rag.normalize;

import org.junit.jupiter.api.Test;
import spring.ai.example.spring_ai_demo.rag.clean.ContentCleaner;
import spring.ai.example.spring_ai_demo.rag.model.ArticleSourceRecord;
import spring.ai.example.spring_ai_demo.rag.model.CleanedContent;
import spring.ai.example.spring_ai_demo.rag.model.RagDocument;
import spring.ai.example.spring_ai_demo.rag.model.RagDocumentSummary;
import spring.ai.example.spring_ai_demo.rag.model.SourceFormat;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;

class RagDocumentNormalizerTest {

    private static final Instant INDEXED_AT = Instant.parse("2026-12-26T00:00:00Z");
    private static final ZoneId SOURCE_ZONE = ZoneId.of("Asia/Shanghai");

    private final ContentCleaner cleaner = new ContentCleaner();
    private final RagDocumentNormalizer normalizer = new RagDocumentNormalizer("Asia/Shanghai");

    @Test
    void shouldFillSafeMetadataDefaultsAndDeduplicateTagsCaseInsensitively() {
        ArticleSourceRecord source = source();
        source.setTitle("  一个标题  ");
        source.setSummary(null);
        source.setCategory(null);
        source.setAuthorName("   ");
        source.setAuthorId(7L);
        source.setTags("Java, java, #RAG, , Spring Cloud");
        source.setContent("第一段。\n\n第二段。");
        source.setCreateTime(LocalDateTime.of(2026, 12, 26, 1, 30));
        source.setUpdateTime(LocalDateTime.of(2026, 12, 26, 2, 0));

        RagDocument document = normalizer.toDocument(source, cleaner.clean(source.getContent()), INDEXED_AT);

        assertThat(document.getTitle()).isEqualTo("一个标题");
        assertThat(document.getSummary()).isEqualTo("第一段。");
        assertThat(document.getAuthorName()).isEqualTo("未知作者");
        assertThat(document.getAuthorId()).isEqualTo(7L);
        assertThat(document.getCategory()).isEqualTo("未分类");
        assertThat(document.getTags()).containsExactly("Java", "RAG", "Spring Cloud");
        assertThat(document.getVisibility()).isEqualTo("PUBLIC");
        assertThat(document.getCanonicalUrl()).isEqualTo("/article/1");
        assertThat(document.getSourceType()).isEqualTo("BLOG_ARTICLE");
        assertThat(document.getSchemaVersion()).isEqualTo("rag-clean-v1");
        assertThat(document.getBlockCount()).isEqualTo(2);
        assertThat(document.getContentHash()).hasSize(64).matches("[0-9a-f]+");
        assertThat(document.getCreatedAt())
                .isEqualTo(LocalDateTime.of(2026, 12, 26, 1, 30).atZone(SOURCE_ZONE).toInstant());
        assertThat(document.getUpdatedAt())
                .isEqualTo(LocalDateTime.of(2026, 12, 26, 2, 0).atZone(SOURCE_ZONE).toInstant());
    }

    @Test
    void shouldUseFirstNonHeadingNonCodeBlockAsSummaryAndSkipNothingImportant() {
        ArticleSourceRecord source = source();
        source.setSummary("");
        source.setTitle("标题");
        source.setAuthorName("");
        source.setCategory("");
        source.setTags(null);
        source.setContent("## 小节\n\n第一段正文。\n\n```java\nint x = 1;\n```");

        RagDocument document = normalizer.toDocument(source, cleaner.clean(source.getContent()), INDEXED_AT);

        assertThat(document.getSourceFormat()).isEqualTo(SourceFormat.MARKDOWN.name());
        assertThat(document.getSummary()).isEqualTo("第一段正文。");
        assertThat(document.getBlocks()).extracting(block -> block.type().name())
                .containsExactly("HEADING", "PARAGRAPH", "CODE");
        assertThat(document.getTags()).isEmpty();
    }

    @Test
    void shouldKeepHashStableAcrossReindexAndUpdateTimeButChangeWithSearchableContent() {
        ArticleSourceRecord source = source();
        CleanedContent cleaned = cleaner.clean(source.getContent());
        RagDocument first = normalizer.toDocument(source, cleaned, INDEXED_AT);

        Instant later = INDEXED_AT.plusSeconds(3600);
        source.setUpdateTime(source.getUpdateTime().plusMinutes(5));
        RagDocument reindexed = normalizer.toDocument(source, cleaned, later);
        assertThat(reindexed.getContentHash()).isEqualTo(first.getContentHash());
        assertThat(reindexed.getIndexedAt()).isAfter(first.getIndexedAt());
        assertThat(reindexed.getUpdatedAt()).isNotEqualTo(first.getUpdatedAt());

        source.setTitle("改过的标题");
        RagDocument titleChanged = normalizer.toDocument(source, cleaned, later);
        assertThat(titleChanged.getContentHash()).isNotEqualTo(first.getContentHash());

        source.setTitle(first.getTitle());
        RagDocument bodyChanged = normalizer.toDocument(source, cleaner.clean(source.getContent() + "\n\n新增正文。"), later);
        assertThat(bodyChanged.getContentHash()).isNotEqualTo(first.getContentHash());

        source.setSummary("新的摘要");
        RagDocument summaryChanged = normalizer.toDocument(source, cleaned, later);
        assertThat(summaryChanged.getContentHash()).isNotEqualTo(first.getContentHash());
    }

    @Test
    void shouldNotPutFullTextIntoTheSummaryView() {
        RagDocumentSummary summary = new RagDocumentSummary(1L, 1L, "t", "c", java.util.List.of("a"),
                "PUBLIC", "PLAIN_TEXT", 3, "hash", INDEXED_AT);
        assertThat(summary.title()).isEqualTo("t");
        assertThat(summary.tags()).containsExactly("a");
    }

    private ArticleSourceRecord source() {
        ArticleSourceRecord source = new ArticleSourceRecord();
        source.setId(1L);
        source.setTitle("原标题");
        source.setContent("原正文");
        source.setSummary("原摘要");
        source.setAuthorId(9L);
        source.setAuthorName("原作者");
        source.setCategory("技术");
        source.setTags("Java,Spring");
        source.setStatus(1);
        source.setDeleted(0);
        source.setCreateTime(LocalDateTime.of(2026, 1, 2, 3, 4));
        source.setUpdateTime(LocalDateTime.of(2026, 1, 3, 3, 4));
        return source;
    }
}
