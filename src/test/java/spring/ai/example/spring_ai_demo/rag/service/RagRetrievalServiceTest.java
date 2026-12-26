package spring.ai.example.spring_ai_demo.rag.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import spring.ai.example.spring_ai_demo.rag.config.RagRetrievalProperties;
import spring.ai.example.spring_ai_demo.rag.embedding.RagEmbeddingClient;
import spring.ai.example.spring_ai_demo.rag.model.RagChunkSearchRow;
import spring.ai.example.spring_ai_demo.rag.model.RetrievedChunk;
import spring.ai.example.spring_ai_demo.rag.repository.RagChunkRepository;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RagRetrievalServiceTest {

    private static final String MODEL = "test-model";

    @Mock
    private RagChunkRepository chunkRepository;
    @Mock
    private RagEmbeddingClient embeddingClient;

    private RagRetrievalProperties properties;
    private RagRetrievalService service;

    @BeforeEach
    void setUp() {
        properties = new RagRetrievalProperties();
        properties.setTopK(3);
        properties.setMinScore(0.1);
        properties.setMaxPerDocument(1);
        properties.setMaxTopK(10);
        service = new RagRetrievalService(chunkRepository, embeddingClient, properties);
    }

    @Test
    void shouldSortByCosineApplyThresholdAndLimitPerDocumentAndTopK() {
        when(embeddingClient.modelId()).thenReturn(MODEL);
        when(embeddingClient.embed(anyList())).thenReturn(List.of(new float[]{1f, 0f}));
        when(chunkRepository.findSearchableRows(MODEL)).thenReturn(List.of(
                row(1, 10, 100, "A", "第一章", "alpha", null, new float[]{1f, 0f}),
                row(2, 10, 100, "A", "第一章", "alpha-dup", null, new float[]{0.8f, 0.6f}),
                row(3, 20, 101, "B", "第二章", "beta", "/article/101", new float[]{0.7f, 0.7141428f}),
                row(4, 30, 102, "C", "", "gamma", null, new float[]{0.5f, 0.8660254f}),
                row(5, 40, 103, "D", "", "irrelevant", null, new float[]{0f, 1f})
        ));

        List<RetrievedChunk> results = service.retrieve("查询");

        assertThat(results).extracting(RetrievedChunk::chunkId).containsExactly(1L, 3L, 4L);
        assertThat(results.get(0).score()).isCloseTo(1.0, org.assertj.core.api.Assertions.within(0.000001));
        assertThat(results.get(1).score()).isCloseTo(0.7, org.assertj.core.api.Assertions.within(0.000001));
        assertThat(results.get(2).score()).isCloseTo(0.5, org.assertj.core.api.Assertions.within(0.000001));
        assertThat(results.get(0).url()).isEqualTo("/article/100");
        assertThat(results.get(1).url()).isEqualTo("/article/101");
        assertThat(results).extracting(RetrievedChunk::articleId).containsExactly(100L, 101L, 102L);
    }

    @Test
    void topKShouldBeClampedByConfiguredMaximumAndExcerptShouldBeShortened() {
        properties.setMaxTopK(2);
        properties.setMaxPerDocument(5);
        when(embeddingClient.modelId()).thenReturn(MODEL);
        when(embeddingClient.embed(anyList())).thenReturn(List.of(new float[]{1f, 0f}));
        when(chunkRepository.findSearchableRows(MODEL)).thenReturn(List.of(
                row(1, 10, 100, "A", "", "长".repeat(250), null, new float[]{1f, 0f}),
                row(2, 20, 100, "A", "", "beta", null, new float[]{0.9f, 0.4358899f}),
                row(3, 30, 100, "A", "", "gamma", null, new float[]{0.8f, 0.6f})
        ));

        List<RetrievedChunk> results = service.retrieve("查询", 99);

        assertThat(results).hasSize(2);
        assertThat(results.get(0).excerpt()).hasSize(183).endsWith("...");
    }

    @Test
    void blankQueryShouldNotCallEmbeddingOrDatabase() {
        assertThat(service.retrieve("  ")).isEmpty();
        verifyNoInteractions(embeddingClient, chunkRepository);
    }

    @Test
    void minScoreAboveAllMatchesShouldReturnEmpty() {
        properties.setMinScore(0.99);
        when(embeddingClient.modelId()).thenReturn(MODEL);
        when(embeddingClient.embed(anyList())).thenReturn(List.of(new float[]{1f, 0f}));
        when(chunkRepository.findSearchableRows(MODEL)).thenReturn(List.of(
                row(1, 10, 100, "A", "", "alpha", null, new float[]{0.5f, 0.8660254f})
        ));

        assertThat(service.retrieve("查询")).isEmpty();
    }

    private RagChunkSearchRow row(long chunkId, long documentId, long sourceId, String title, String heading,
                                  String text, String canonicalUrl, float[] embedding) {
        return new RagChunkSearchRow(chunkId, documentId, "BLOG_ARTICLE", sourceId, title, heading, text,
                canonicalUrl, embedding);
    }
}
