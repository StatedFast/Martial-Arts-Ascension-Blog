package spring.ai.example.spring_ai_demo.rag.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import spring.ai.example.spring_ai_demo.rag.clean.ContentCleaner;
import spring.ai.example.spring_ai_demo.rag.config.RagIngestionProperties;
import spring.ai.example.spring_ai_demo.rag.model.ArticleSourceRecord;
import spring.ai.example.spring_ai_demo.rag.model.IngestionMode;
import spring.ai.example.spring_ai_demo.rag.model.IngestionReport;
import spring.ai.example.spring_ai_demo.rag.model.RagDocument;
import spring.ai.example.spring_ai_demo.rag.normalize.RagDocumentNormalizer;
import spring.ai.example.spring_ai_demo.rag.repository.RagArticleSourceRepository;
import spring.ai.example.spring_ai_demo.rag.repository.RagDocumentRepository;
import spring.ai.example.spring_ai_demo.rag.repository.RagIngestionRunRepository;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RagIngestionServiceTest {

    private static final String SOURCE_TYPE = "BLOG_ARTICLE";
    private static final String PIPELINE_KEY = "blog_article:incremental";
    private static final Instant INDEXED_AT = Instant.parse("2026-12-26T00:00:00Z");

    @Mock
    private RagArticleSourceRepository sourceRepository;
    @Mock
    private RagDocumentRepository documentRepository;
    @Mock
    private RagIngestionRunRepository runRepository;
    @Mock
    private RagIndexingService indexingService;

    private final ContentCleaner cleaner = new ContentCleaner();
    private final RagDocumentNormalizer normalizer = new RagDocumentNormalizer("Asia/Shanghai");
    private RagIngestionService service;

    @BeforeEach
    void setUp() {
        service = new RagIngestionService(sourceRepository, documentRepository, runRepository,
                cleaner, normalizer, indexingService, new RagIngestionProperties());
    }

    @Test
    void fullRunShouldPaginateAndInsertUpdateSkipAndRemoveStaleDocuments() {
        List<ArticleSourceRecord> sources = new ArrayList<>();
        Map<Long, String> expectedHashes = new HashMap<>();
        for (long id = 1; id <= 101; id++) {
            ArticleSourceRecord source = published(id, "第" + id + "篇正文");
            sources.add(source);
            expectedHashes.put(id, hash(source));
        }
        when(sourceRepository.scanPublishedAfter(0L, 100)).thenReturn(sources.subList(0, 100));
        when(sourceRepository.scanPublishedAfter(100L, 100)).thenReturn(sources.subList(100, 101));

        when(documentRepository.findContentHash(eq(SOURCE_TYPE), anyLong())).thenAnswer(invocation -> {
            long id = invocation.getArgument(1);
            if (id == 1L) {
                return Optional.empty();
            }
            if (id == 3L) {
                return Optional.of("old-hash");
            }
            return Optional.of(expectedHashes.get(id));
        });
        List<Long> existingIds = new ArrayList<>();
        for (long id = 1; id <= 101; id++) {
            existingIds.add(id);
        }
        existingIds.add(999L);
        when(documentRepository.findSourceIds(SOURCE_TYPE)).thenReturn(existingIds);
        when(documentRepository.deleteBySourceIds(SOURCE_TYPE, List.of(999L))).thenReturn(1);

        IngestionReport report = service.ingest(IngestionMode.FULL);

        assertThat(report.getMode()).isEqualTo(IngestionMode.FULL);
        assertThat(report.getStatus()).isEqualTo("SUCCESS");
        assertThat(report.getScanned()).isEqualTo(101);
        assertThat(report.getCreated()).isEqualTo(1);
        assertThat(report.getUpdated()).isEqualTo(1);
        assertThat(report.getSkipped()).isEqualTo(99);
        assertThat(report.getRemoved()).isEqualTo(1);
        assertThat(report.getFailed()).isZero();
        assertThat(report.getErrorMessage()).isNull();

        ArgumentCaptor<RagDocument> inserted = ArgumentCaptor.forClass(RagDocument.class);
        verify(documentRepository).insert(inserted.capture());
        assertThat(inserted.getValue().getTitle()).isEqualTo("文章1");
        verify(documentRepository).update(any(RagDocument.class));
        verify(indexingService, times(2)).indexDocument(any(RagDocument.class));
        verify(indexingService, times(99)).ensureIndexed(any(RagDocument.class));
        verify(runRepository).insertRunning(eq(report.getRunId()), eq(IngestionMode.FULL), any(Instant.class));
        verify(runRepository).finish(report);
        verify(runRepository, never()).saveCheckpoint(anyString(), any(LocalDateTime.class));
    }

    @Test
    void incrementalRunShouldRemoveUnpublishedArticleAndAdvanceCheckpointToLatestChange() {
        LocalDateTime checkpoint = LocalDateTime.of(2026, 12, 26, 10, 0);
        LocalDateTime expectedSince = LocalDateTime.of(2026, 12, 26, 9, 58);
        when(runRepository.findCheckpoint(PIPELINE_KEY)).thenReturn(Optional.of(checkpoint));
        ArticleSourceRecord stillPublished = published(1L, "正文");
        stillPublished.setUpdateTime(LocalDateTime.of(2026, 12, 26, 10, 0));
        ArticleSourceRecord unpublished = published(2L, "正文");
        unpublished.setStatus(0);
        unpublished.setUpdateTime(LocalDateTime.of(2026, 12, 26, 10, 1));
        when(sourceRepository.scanChangedSince(expectedSince, expectedSince, 0L, 100))
                .thenReturn(List.of(stillPublished, unpublished));
        when(documentRepository.findContentHash(SOURCE_TYPE, 1L))
                .thenReturn(Optional.of(hash(stillPublished)));
        when(documentRepository.deleteBySource(SOURCE_TYPE, 2L)).thenReturn(1);

        IngestionReport report = service.ingest(IngestionMode.INCREMENTAL);

        assertThat(report.getStatus()).isEqualTo("SUCCESS");
        assertThat(report.getScanned()).isEqualTo(2);
        assertThat(report.getSkipped()).isEqualTo(1);
        assertThat(report.getRemoved()).isEqualTo(1);
        assertThat(report.getCreated()).isZero();
        verify(runRepository).saveCheckpoint(PIPELINE_KEY, LocalDateTime.of(2026, 12, 26, 10, 1));
        verify(documentRepository, never()).insert(any());
        verify(documentRepository, never()).update(any());
        verify(indexingService).ensureIndexed(any(RagDocument.class));
    }

    @Test
    void incrementalRunShouldNotAdvanceCheckpointWhenAnArticleFails() {
        LocalDateTime checkpoint = LocalDateTime.of(2026, 12, 26, 10, 0);
        LocalDateTime expectedSince = LocalDateTime.of(2026, 12, 26, 9, 58);
        when(runRepository.findCheckpoint(PIPELINE_KEY)).thenReturn(Optional.of(checkpoint));
        ArticleSourceRecord source = published(1L, "正文");
        source.setUpdateTime(LocalDateTime.of(2026, 12, 26, 10, 0));
        when(sourceRepository.scanChangedSince(expectedSince, expectedSince, 0L, 100))
                .thenReturn(List.of(source));
        when(documentRepository.findContentHash(SOURCE_TYPE, 1L)).thenReturn(Optional.empty());
        org.mockito.Mockito.doThrow(new RuntimeException("insert failed"))
                .when(documentRepository).insert(any(RagDocument.class));

        IngestionReport report = service.ingest(IngestionMode.INCREMENTAL);

        assertThat(report.getStatus()).isEqualTo("FAILED");
        assertThat(report.getFailed()).isEqualTo(1);
        assertThat(report.getErrorMessage()).contains("articleId=1", "insert failed");
        verify(runRepository, never()).saveCheckpoint(anyString(), any(LocalDateTime.class));
        verify(runRepository).finish(report);
    }

    @Test
    void shouldRejectAnOverlappingRunWhileLockIsHeld() throws Exception {
        // 借用 FULL 扫描的阻塞来证明锁存在；另一个线程拿不到锁时应明确拒绝，而不是并发写。
        java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        when(sourceRepository.scanPublishedAfter(0L, 100)).thenAnswer(invocation -> {
            entered.countDown();
            release.await();
            return List.of();
        });
        when(documentRepository.findSourceIds(SOURCE_TYPE)).thenReturn(List.of());
        when(documentRepository.deleteBySourceIds(eq(SOURCE_TYPE), eq(List.of()))).thenReturn(0);

        Thread first = new Thread(() -> service.ingest(IngestionMode.FULL));
        first.start();
        entered.await();

        assertThatThrownBy(() -> service.ingest(IngestionMode.INCREMENTAL))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("在运行");

        release.countDown();
        first.join();
    }

    private ArticleSourceRecord published(long id, String content) {
        ArticleSourceRecord source = new ArticleSourceRecord();
        source.setId(id);
        source.setTitle("文章" + id);
        source.setContent(content);
        source.setSummary("摘要" + id);
        source.setAuthorId(1L);
        source.setAuthorName("作者");
        source.setCategory("技术");
        source.setTags("Java");
        source.setStatus(1);
        source.setDeleted(0);
        source.setCreateTime(LocalDateTime.of(2026, 1, 1, 0, 0));
        source.setUpdateTime(LocalDateTime.of(2026, 1, 2, 0, 0));
        return source;
    }

    private String hash(ArticleSourceRecord source) {
        return normalizer.toDocument(source, cleaner.clean(source.getContent()), INDEXED_AT).getContentHash();
    }
}
