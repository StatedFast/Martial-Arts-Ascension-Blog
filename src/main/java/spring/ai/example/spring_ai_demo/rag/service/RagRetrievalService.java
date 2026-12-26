package spring.ai.example.spring_ai_demo.rag.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import spring.ai.example.spring_ai_demo.rag.config.RagRetrievalProperties;
import spring.ai.example.spring_ai_demo.rag.embedding.RagEmbeddingClient;
import spring.ai.example.spring_ai_demo.rag.embedding.RagVectors;
import spring.ai.example.spring_ai_demo.rag.model.RagChunkSearchRow;
import spring.ai.example.spring_ai_demo.rag.model.RetrievedChunk;
import spring.ai.example.spring_ai_demo.rag.repository.RagChunkRepository;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 显式向量检索：问题 -> embedding -> 余弦相似度 -> 阈值 -> 每篇限流 -> Top-K。
 *
 * <p>不依赖 ChatClient 的自动工具选择，因此即使模型不主动调用工具，也会先拿到相关片段；
 * 检索结果仍然会作为资料交给模型，模型保留 MCP 工具用于排行、统计等非语义查询。
 */
@Service
@RequiredArgsConstructor
public class RagRetrievalService {

    private final RagChunkRepository chunkRepository;
    private final RagEmbeddingClient embeddingClient;
    private final RagRetrievalProperties properties;

    public List<RetrievedChunk> retrieve(String query) {
        return retrieve(query, properties.getTopK());
    }

    /**
     * @param topK 会被夹在 1 与 rag.retrieval.max-top-k 之间
     */
    public List<RetrievedChunk> retrieve(String query, int topK) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        String normalizedQuery = query.strip();
        List<float[]> queryVectors = embeddingClient.embed(List.of(normalizedQuery));
        if (queryVectors == null || queryVectors.isEmpty() || queryVectors.get(0) == null) {
            return List.of();
        }
        float[] queryVector = queryVectors.get(0);
        List<RagChunkSearchRow> rows = chunkRepository.findSearchableRows(embeddingClient.modelId());
        if (rows.isEmpty()) {
            return List.of();
        }

        List<ScoredRow> scored = new ArrayList<>(rows.size());
        for (RagChunkSearchRow row : rows) {
            if (row.embedding() == null || row.embedding().length != queryVector.length) {
                continue;
            }
            double score = RagVectors.cosine(queryVector, row.embedding());
            if (Double.isFinite(score) && score >= properties.getMinScore()) {
                scored.add(new ScoredRow(row, score));
            }
        }
        scored.sort(Comparator.comparingDouble(ScoredRow::score).reversed()
                .thenComparingLong(item -> item.row().chunkId()));

        int safeTopK = Math.max(1, Math.min(topK, Math.max(1, properties.getMaxTopK())));
        int perDocument = Math.max(1, properties.getMaxPerDocument());
        Map<Long, Integer> perDocumentCount = new HashMap<>();
        List<RetrievedChunk> results = new ArrayList<>(safeTopK);
        for (ScoredRow item : scored) {
            long documentId = item.row().documentId();
            int used = perDocumentCount.getOrDefault(documentId, 0);
            if (used >= perDocument) {
                continue;
            }
            perDocumentCount.put(documentId, used + 1);
            results.add(toRetrieved(item));
            if (results.size() >= safeTopK) {
                break;
            }
        }
        return List.copyOf(results);
    }

    private RetrievedChunk toRetrieved(ScoredRow item) {
        RagChunkSearchRow row = item.row();
        String url = row.canonicalUrl() == null || row.canonicalUrl().isBlank()
                ? "/article/" + row.sourceId() : row.canonicalUrl();
        return new RetrievedChunk(row.chunkId(), row.sourceId(), row.title(), row.headingPath(),
                row.chunkText(), excerpt(row.chunkText(), 180), item.score(), url);
    }

    private String excerpt(String text, int maxLength) {
        String flat = text == null ? "" : text.replaceAll("\\s+", " ").strip();
        if (flat.length() <= maxLength) {
            return flat;
        }
        int cut = maxLength;
        if (cut > 1 && Character.isHighSurrogate(flat.charAt(cut - 1))
                && Character.isLowSurrogate(flat.charAt(cut))) {
            cut--;
        }
        return flat.substring(0, cut) + "...";
    }

    private record ScoredRow(RagChunkSearchRow row, double score) {
    }
}
