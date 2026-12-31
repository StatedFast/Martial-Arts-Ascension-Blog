package spring.ai.example.spring_ai_demo.rag.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import spring.ai.example.spring_ai_demo.rag.config.RagRerankProperties;
import spring.ai.example.spring_ai_demo.rag.config.RagRetrievalProperties;
import spring.ai.example.spring_ai_demo.rag.embedding.RagEmbeddingClient;
import spring.ai.example.spring_ai_demo.rag.model.RagAccessScope;
import spring.ai.example.spring_ai_demo.rag.model.RagChunkSearchRow;
import spring.ai.example.spring_ai_demo.rag.model.RetrievedChunk;
import spring.ai.example.spring_ai_demo.rag.repository.RagChunkRepository;
import spring.ai.example.spring_ai_demo.rag.rerank.RagReranker;
import spring.ai.example.spring_ai_demo.rag.retrieval.RagBm25Ranker;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RagRetrievalServiceTest {

    private static final String MODEL = "test-model";
    private static final String QUERY = "查询";

    @Mock
    private RagChunkRepository chunkRepository;
    @Mock
    private RagEmbeddingClient embeddingClient;
    @Mock
    private RagBm25Ranker bm25Ranker;
    @Mock
    private RagReranker reranker;
    @Mock
    private RagArticleAccessPolicy articleAccessPolicy;

    private RagRetrievalProperties properties;
    private RagRetrievalService service;

    @BeforeEach
    void setUp() {
        properties = new RagRetrievalProperties();
        properties.setTopK(3);
        properties.setMinScore(0.1);
        properties.setMaxPerDocument(1);
        properties.setMaxTopK(10);
        properties.setMode("vector");
        lenient().when(reranker.isAvailable()).thenReturn(false);
        lenient().when(articleAccessPolicy.visibleArticleIds(anyCollection(), any(RagAccessScope.class)))
                .thenAnswer(invocation -> Set.copyOf((Collection<Long>) invocation.getArgument(0)));
        service = new RagRetrievalService(chunkRepository, embeddingClient, properties,
                bm25Ranker, reranker, new RagRerankProperties(), articleAccessPolicy);
    }

    @Test
    void shouldSortByCosineApplyThresholdAndLimitPerDocumentAndTopK() {
        when(embeddingClient.modelId()).thenReturn(MODEL);
        when(embeddingClient.embed(anyList())).thenReturn(List.of(new float[]{1f, 0f}));
        when(chunkRepository.searchSimilar(eq(MODEL), any(float[].class), eq(20), any(RagAccessScope.class), isNull())).thenReturn(List.of(
                row(1, 10, 100, "A", "第一章", "alpha", null, 1.0),
                row(2, 10, 100, "A", "第一章", "alpha-dup", null, 0.8),
                row(3, 20, 101, "B", "第二章", "beta", "/article/101", 0.7),
                row(4, 30, 102, "C", "", "gamma", null, 0.5),
                row(5, 40, 103, "D", "", "irrelevant", null, 0.0)
        ));

        List<RetrievedChunk> results = service.retrieve(QUERY);

        assertThat(results).extracting(RetrievedChunk::chunkId).containsExactly(1L, 3L, 4L);
        assertThat(results.get(0).score()).isCloseTo(1.0, within(0.000001));
        assertThat(results.get(1).score()).isCloseTo(0.7, within(0.000001));
        assertThat(results.get(2).score()).isCloseTo(0.5, within(0.000001));
        assertThat(results.get(0).url()).isEqualTo("/article/100");
        assertThat(results.get(1).url()).isEqualTo("/article/101");
        assertThat(results).extracting(RetrievedChunk::articleId).containsExactly(100L, 101L, 102L);
        assertThat(results).extracting(RetrievedChunk::retrievalMode).containsOnly("vector");
        assertThat(results).extracting(RetrievedChunk::lexicalScore).containsOnlyNulls();
        verifyNoInteractions(bm25Ranker);
    }

    @Test
    void topKShouldBeClampedByConfiguredMaximumAndExcerptShouldBeShortened() {
        properties.setMaxTopK(2);
        properties.setMaxPerDocument(5);
        when(embeddingClient.modelId()).thenReturn(MODEL);
        when(embeddingClient.embed(anyList())).thenReturn(List.of(new float[]{1f, 0f}));
        when(chunkRepository.searchSimilar(eq(MODEL), any(float[].class), eq(20), any(RagAccessScope.class), isNull())).thenReturn(List.of(
                row(1, 10, 100, "A", "", "长".repeat(250), null, 1.0),
                row(2, 20, 100, "A", "", "beta", null, 0.9),
                row(3, 30, 100, "A", "", "gamma", null, 0.8)
        ));

        List<RetrievedChunk> results = service.retrieve(QUERY, 99);

        assertThat(results).hasSize(2);
        assertThat(results.get(0).excerpt()).hasSize(183).endsWith("...");
    }

    @Test
    void blankQueryShouldNotCallEmbeddingOrDatabase() {
        assertThat(service.retrieve("  ")).isEmpty();
        verifyNoInteractions(embeddingClient, chunkRepository, bm25Ranker, reranker);
    }

    @Test
    void minScoreAboveAllMatchesShouldReturnEmpty() {
        properties.setMinScore(0.99);
        when(embeddingClient.modelId()).thenReturn(MODEL);
        when(embeddingClient.embed(anyList())).thenReturn(List.of(new float[]{1f, 0f}));
        when(chunkRepository.searchSimilar(eq(MODEL), any(float[].class), eq(20), any(RagAccessScope.class), isNull())).thenReturn(List.of(
                row(1, 10, 100, "A", "", "alpha", null, 0.5)
        ));

        assertThat(service.retrieve(QUERY)).isEmpty();
    }

    @Test
    void hybridShouldUseRrfThenRerankerScores() {
        properties.setMode("hybrid");
        properties.setMaxPerDocument(3);
        RagChunkSearchRow one = row(1, 10, 100, "A", "第一章", "alpha", null, 0.9);
        RagChunkSearchRow two = row(2, 20, 101, "B", "第二章", "beta", null, 0.8);
        RagChunkSearchRow three = row(3, 30, 102, "C", "第三章", "gamma", null, 0.0);
        when(embeddingClient.modelId()).thenReturn(MODEL);
        when(embeddingClient.embed(anyList())).thenReturn(List.of(new float[]{1f, 0f}));
        when(chunkRepository.searchSimilar(eq(MODEL), any(float[].class), eq(20), any(RagAccessScope.class), isNull())).thenReturn(List.of(one, two));
        when(chunkRepository.findAccessibleChunks(any(RagAccessScope.class), isNull())).thenReturn(List.of(one, two, three));
        when(bm25Ranker.rank(eq(QUERY), anyList(), eq(20))).thenReturn(List.of(
                new RagBm25Ranker.LexicalHit(two, 5.0),
                new RagBm25Ranker.LexicalHit(three, 4.0)
        ));
        when(reranker.isAvailable()).thenReturn(true);
        when(reranker.rerank(eq(QUERY), anyList())).thenReturn(List.of(
                new RagReranker.RerankHit(3, 0.95),
                new RagReranker.RerankHit(1, 0.90),
                new RagReranker.RerankHit(2, 0.20)
        ));

        List<RetrievedChunk> results = service.retrieve(QUERY);

        assertThat(results).extracting(RetrievedChunk::chunkId).containsExactly(3L, 1L, 2L);
        assertThat(results).extracting(RetrievedChunk::rerankScore).containsExactly(0.95, 0.90, 0.20);
        assertThat(results).extracting(RetrievedChunk::retrievalMode).containsOnly("hybrid");
        RetrievedChunk first = results.get(1);
        assertThat(first.vectorScore()).isCloseTo(0.9, within(0.000001));
        assertThat(first.lexicalScore()).isNull();
        assertThat(first.vectorRank()).isEqualTo(1);
        assertThat(first.lexicalRank()).isNull();
        assertThat(first.rrfScore()).isCloseTo(1.0 / 61.0, within(0.000001));
        RetrievedChunk both = results.get(2);
        assertThat(both.vectorRank()).isEqualTo(2);
        assertThat(both.lexicalRank()).isEqualTo(1);
        assertThat(both.rrfScore()).isCloseTo(1.0 / 62.0 + 1.0 / 61.0, within(0.000001));
    }

    @Test
    void hybridShouldDropRerankResultsBelowEvidenceThreshold() {
        properties.setMode("hybrid");
        properties.setMinScore(0.1);
        RagChunkSearchRow relevant = row(1, 10, 100, "A", "第一章", "alpha", null, 0.9);
        RagChunkSearchRow irrelevant = row(2, 20, 101, "B", "第二章", "beta", null, 0.8);
        when(embeddingClient.modelId()).thenReturn(MODEL);
        when(embeddingClient.embed(anyList())).thenReturn(List.of(new float[]{1f, 0f}));
        when(chunkRepository.searchSimilar(eq(MODEL), any(float[].class), eq(20),
                any(RagAccessScope.class), isNull())).thenReturn(List.of(relevant, irrelevant));
        when(chunkRepository.findAccessibleChunks(any(RagAccessScope.class), isNull()))
                .thenReturn(List.of(relevant, irrelevant));
        when(bm25Ranker.rank(eq(QUERY), anyList(), eq(20))).thenReturn(List.of());
        when(reranker.isAvailable()).thenReturn(true);
        when(reranker.rerank(eq(QUERY), anyList())).thenReturn(List.of(
                new RagReranker.RerankHit(1, 0.9),
                new RagReranker.RerankHit(2, 0.09)
        ));

        List<RetrievedChunk> results = service.retrieve(QUERY);

        assertThat(results).extracting(RetrievedChunk::chunkId).containsExactly(1L);
    }

    @Test
    void hybridShouldFallbackToRrfWhenRerankerFails() {
        properties.setMode("hybrid");
        properties.setMaxPerDocument(3);
        RagChunkSearchRow one = row(1, 10, 100, "A", "第一章", "alpha", null, 0.9);
        RagChunkSearchRow two = row(2, 20, 101, "B", "第二章", "beta", null, 0.8);
        RagChunkSearchRow three = row(3, 30, 102, "C", "第三章", "gamma", null, 0.0);
        when(embeddingClient.modelId()).thenReturn(MODEL);
        when(embeddingClient.embed(anyList())).thenReturn(List.of(new float[]{1f, 0f}));
        when(chunkRepository.searchSimilar(eq(MODEL), any(float[].class), eq(20), any(RagAccessScope.class), isNull())).thenReturn(List.of(one, two));
        when(chunkRepository.findAccessibleChunks(any(RagAccessScope.class), isNull())).thenReturn(List.of(one, two, three));
        when(bm25Ranker.rank(eq(QUERY), anyList(), eq(20))).thenReturn(List.of(
                new RagBm25Ranker.LexicalHit(two, 5.0),
                new RagBm25Ranker.LexicalHit(three, 4.0)
        ));
        when(reranker.isAvailable()).thenReturn(true);
        when(reranker.rerank(eq(QUERY), anyList())).thenThrow(new IllegalStateException("onnx unavailable"));

        List<RetrievedChunk> results = service.retrieve(QUERY);

        assertThat(results).extracting(RetrievedChunk::chunkId).containsExactly(2L, 1L, 3L);
        assertThat(results).extracting(RetrievedChunk::rerankScore).containsOnlyNulls();
        assertThat(results).extracting(RetrievedChunk::retrievalMode).containsOnly("hybrid");
        assertThat(results.get(0).score()).isCloseTo(1.0 / 62.0 + 1.0 / 61.0, within(0.000001));
    }

    @Test
    void lexicalModeShouldOnlyUseBm25() {
        properties.setMode("lexical");
        properties.setMaxPerDocument(1);
        RagChunkSearchRow one = row(1, 10, 100, "A", "", "韩立突破", null, 0.0);
        RagChunkSearchRow two = row(2, 20, 101, "B", "", "韩立筑基", null, 0.0);
        when(chunkRepository.findAccessibleChunks(any(RagAccessScope.class), isNull())).thenReturn(List.of(one, two));
        when(bm25Ranker.rank(eq("韩立突破"), anyList(), eq(20))).thenReturn(List.of(
                new RagBm25Ranker.LexicalHit(one, 2.5),
                new RagBm25Ranker.LexicalHit(two, 1.0)
        ));

        List<RetrievedChunk> results = service.retrieve("韩立突破");

        assertThat(results).extracting(RetrievedChunk::chunkId).containsExactly(1L, 2L);
        assertThat(results).extracting(RetrievedChunk::lexicalScore).containsExactly(2.5, 1.0);
        assertThat(results).extracting(RetrievedChunk::vectorScore).containsOnlyNulls();
        assertThat(results).extracting(RetrievedChunk::retrievalMode).containsOnly("lexical");
        verifyNoInteractions(embeddingClient);
        verify(reranker, never()).rerank(any(), anyList());
    }

    @Test
    void invalidModeShouldFailFast() {
        properties.setMode("magic");

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.retrieve(QUERY))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("rag.retrieval.mode");
    }

    private RagChunkSearchRow row(long chunkId, long documentId, long sourceId, String title, String heading,
                                  String text, String canonicalUrl, double score) {
        return new RagChunkSearchRow(chunkId, documentId, "BLOG_ARTICLE", sourceId, title, heading, text,
                canonicalUrl, score);
    }
}
