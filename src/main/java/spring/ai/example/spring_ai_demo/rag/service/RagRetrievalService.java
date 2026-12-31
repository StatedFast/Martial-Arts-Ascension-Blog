package spring.ai.example.spring_ai_demo.rag.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import spring.ai.example.spring_ai_demo.rag.config.RagRerankProperties;
import spring.ai.example.spring_ai_demo.rag.config.RagRetrievalProperties;
import spring.ai.example.spring_ai_demo.rag.embedding.RagEmbeddingClient;
import spring.ai.example.spring_ai_demo.rag.model.RagAccessScope;
import spring.ai.example.spring_ai_demo.rag.model.RagChunkSearchRow;
import spring.ai.example.spring_ai_demo.rag.model.RetrievedChunk;
import spring.ai.example.spring_ai_demo.rag.repository.RagChunkRepository;
import spring.ai.example.spring_ai_demo.rag.rerank.RagReranker;
import spring.ai.example.spring_ai_demo.rag.retrieval.RagBm25Ranker;
import spring.ai.example.spring_ai_demo.rag.retrieval.RagRrfFusion;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * RAG 检索流水线：向量召回 + BM25 召回 -> RRF 融合 -> BGE rerank -> 每篇限流 -> Top-K。
 *
 * <p>vector/lexical 单路模式保留为可调开关，方便定位某一通道或做消融；
 * 默认 hybrid 使用 RRF，所以两种召回分数不需要处于同一个量纲。
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class RagRetrievalService {

    private static final String MODE_VECTOR = "vector";
    private static final String MODE_LEXICAL = "lexical";
    private static final String MODE_HYBRID = "hybrid";

    private final RagChunkRepository chunkRepository;
    private final RagEmbeddingClient embeddingClient;
    private final RagRetrievalProperties properties;
    private final RagBm25Ranker bm25Ranker;
    private final RagReranker reranker;
    private final RagRerankProperties rerankProperties;
    private final RagArticleAccessPolicy articleAccessPolicy;

    public List<RetrievedChunk> retrieve(String query) {
        return retrieve(query, properties.getTopK(), RagAccessScope.anonymous(), null);
    }

    /**
     * @param topK 会被夹在 1 与 rag.retrieval.max-top-k 之间
     */
    public List<RetrievedChunk> retrieve(String query, int topK) {
        return retrieve(query, topK, RagAccessScope.anonymous(), null);
    }

    public List<RetrievedChunk> retrieve(String query, RagAccessScope scope) {
        return retrieve(query, properties.getTopK(), scope, null);
    }

    public List<RetrievedChunk> retrieve(String query, int topK, RagAccessScope scope) {
        return retrieve(query, topK, scope, null);
    }

    /**
     * 在一篇文章内检索相关片段，供 getArticleDetail 工具取代“整篇截断”。
     */
    public List<RetrievedChunk> retrieveForArticle(String query, long articleId, RagAccessScope scope) {
        return retrieve(query, properties.getTopK(), scope, articleId);
    }

    private List<RetrievedChunk> retrieve(String query, int topK, RagAccessScope scope, Long articleId) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        RagAccessScope effectiveScope = scope == null ? RagAccessScope.anonymous() : scope;
        String normalizedQuery = query.strip();
        String mode = retrievalMode();
        int safeTopK = Math.max(1, Math.min(topK, Math.max(1, properties.getMaxTopK())));
        int candidateLimit = Math.max(safeTopK * Math.max(1, properties.getCandidateMultiplier()),
                Math.max(1, properties.getMinCandidateLimit()));

        List<RagRrfFusion.VectorHit> vectorHits = List.of();
        List<RagBm25Ranker.LexicalHit> lexicalHits = List.of();
        List<RagRrfFusion.FusedCandidate> fused = new ArrayList<>();
        if (MODE_VECTOR.equals(mode)) {
            vectorHits = vectorCandidates(normalizedQuery, candidateLimit, effectiveScope, articleId);
            for (int i = 0; i < vectorHits.size(); i++) {
                RagRrfFusion.VectorHit hit = vectorHits.get(i);
                fused.add(new RagRrfFusion.FusedCandidate(hit.row(), hit.score(), null, i + 1, null, null));
            }
        } else if (MODE_LEXICAL.equals(mode)) {
            lexicalHits = lexicalCandidates(normalizedQuery, candidateLimit, effectiveScope, articleId);
            for (int i = 0; i < lexicalHits.size(); i++) {
                RagBm25Ranker.LexicalHit hit = lexicalHits.get(i);
                fused.add(new RagRrfFusion.FusedCandidate(hit.row(), null, hit.score(), null, i + 1, null));
            }
        } else {
            vectorHits = vectorCandidates(normalizedQuery, candidateLimit, effectiveScope, articleId);
            lexicalHits = lexicalCandidates(normalizedQuery, candidateLimit, effectiveScope, articleId);
            fused = new ArrayList<>(RagRrfFusion.fuse(vectorHits, lexicalHits,
                    Math.max(1, properties.getRrfK()),
                    properties.getVectorWeight(), properties.getLexicalWeight()));
        }
        if (fused.isEmpty()) {
            return List.of();
        }

        int rerankLimit = Math.max(safeTopK, Math.max(1, rerankProperties.getMaxCandidates()));
        List<RagRrfFusion.FusedCandidate> shortlist = fused.subList(0, Math.min(fused.size(), rerankLimit));
        Map<Long, Double> rerankScores = rerank(normalizedQuery, shortlist);

        List<RankedCandidate> ranked = new ArrayList<>(shortlist.size());
        for (RagRrfFusion.FusedCandidate candidate : shortlist) {
            Double rerankScore = rerankScores.get(candidate.row().chunkId());
            double finalScore = rerankScore != null ? rerankScore : fallbackScore(mode, candidate);
            ranked.add(new RankedCandidate(candidate, finalScore, rerankScore));
        }
        ranked.sort(Comparator.comparingDouble(RankedCandidate::finalScore).reversed()
                .thenComparing(Comparator.comparingDouble((RankedCandidate item) ->
                        fallbackScore(mode, item.candidate())).reversed())
                .thenComparingLong(item -> item.candidate().row().chunkId()));

        int perDocument = Math.max(1, properties.getMaxPerDocument());
        Map<Long, Integer> perDocumentCount = new HashMap<>();
        List<RetrievedChunk> results = new ArrayList<>(safeTopK);
        for (RankedCandidate item : ranked) {
            RagChunkSearchRow row = item.candidate().row();
            long documentId = row.documentId();
            int used = perDocumentCount.getOrDefault(documentId, 0);
            if (used >= perDocument) {
                continue;
            }
            // reranker 的分数是证据与问题的相关性置信度，低于阈值时宁可让模型回答“无法确定”，
            // 也不把明显无关的片段送进上下文。未启用/失败回退 RRF 时没有 rerankScore，不套用此阈值。
            if (item.rerankScore() != null && item.rerankScore() < properties.getMinScore()) {
                continue;
            }
            perDocumentCount.put(documentId, used + 1);
            results.add(toRetrieved(mode, item));
            if (results.size() >= safeTopK) {
                break;
            }
        }
        return List.copyOf(results);
    }

    private String retrievalMode() {
        String mode = properties.getMode() == null ? MODE_HYBRID
                : properties.getMode().trim().toLowerCase(Locale.ROOT);
        if (!MODE_VECTOR.equals(mode) && !MODE_LEXICAL.equals(mode) && !MODE_HYBRID.equals(mode)) {
            throw new IllegalStateException("不支持的 rag.retrieval.mode: " + properties.getMode()
                    + "，只能是 vector、lexical 或 hybrid");
        }
        return mode;
    }

    private List<RagRrfFusion.VectorHit> vectorCandidates(String query, int candidateLimit,
                                                           RagAccessScope scope, Long articleId) {
        List<float[]> queryVectors = embeddingClient.embed(List.of(query));
        if (queryVectors == null || queryVectors.isEmpty() || queryVectors.get(0) == null) {
            return List.of();
        }
        List<RagChunkSearchRow> rows = visibleOnly(chunkRepository.searchSimilar(
                embeddingClient.modelId(), queryVectors.get(0), candidateLimit, scope, articleId), scope);
        List<RagRrfFusion.VectorHit> hits = new ArrayList<>(rows.size());
        for (RagChunkSearchRow row : rows) {
            double score = row.score();
            if (Double.isFinite(score) && score >= properties.getMinScore()) {
                hits.add(new RagRrfFusion.VectorHit(row, score));
            }
        }
        hits.sort(Comparator.comparingDouble(RagRrfFusion.VectorHit::score).reversed()
                .thenComparingLong(hit -> hit.row().chunkId()));
        return hits;
    }

    private List<RagBm25Ranker.LexicalHit> lexicalCandidates(String query, int candidateLimit,
                                                              RagAccessScope scope, Long articleId) {
        return bm25Ranker.rank(query,
                visibleOnly(chunkRepository.findAccessibleChunks(scope, articleId), scope), candidateLimit);
    }

    /**
     * 以 MySQL 当前文章状态做二次权限/可见性校验。
     * postgres 的 visibility 只是快照：文章下架后、增量采集删除旧 chunk 前，旧向量仍可能被召回。
     */
    private List<RagChunkSearchRow> visibleOnly(List<RagChunkSearchRow> rows, RagAccessScope scope) {
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        Set<Long> articleIds = rows.stream()
                .filter(row -> "BLOG_ARTICLE".equals(row.sourceType()))
                .map(RagChunkSearchRow::sourceId)
                .collect(Collectors.toSet());
        Set<Long> visibleIds = articleAccessPolicy.visibleArticleIds(articleIds, scope);
        return rows.stream()
                .filter(row -> !"BLOG_ARTICLE".equals(row.sourceType()) || visibleIds.contains(row.sourceId()))
                .toList();
    }

    private double fallbackScore(String mode, RagRrfFusion.FusedCandidate candidate) {
        if (MODE_VECTOR.equals(mode)) {
            return candidate.vectorScore() == null ? 0.0 : candidate.vectorScore();
        }
        if (MODE_LEXICAL.equals(mode)) {
            return candidate.lexicalScore() == null ? 0.0 : candidate.lexicalScore();
        }
        return candidate.rrfScore() == null ? 0.0 : candidate.rrfScore();
    }

    private Map<Long, Double> rerank(String query, List<RagRrfFusion.FusedCandidate> candidates) {
        if (!reranker.isAvailable() || candidates.isEmpty()) {
            return Map.of();
        }
        List<RagReranker.RerankDocument> documents = new ArrayList<>(candidates.size());
        for (RagRrfFusion.FusedCandidate candidate : candidates) {
            RagChunkSearchRow row = candidate.row();
            documents.add(new RagReranker.RerankDocument(row.chunkId(), row.title(), row.headingPath(),
                    row.chunkText()));
        }
        try {
            List<RagReranker.RerankHit> hits = reranker.rerank(query, documents);
            if (hits == null || hits.size() != candidates.size()) {
                log.warn("reranker 返回数量不匹配，回退 RRF：期望 {}，实际 {}",
                        candidates.size(), hits == null ? 0 : hits.size());
                return Map.of();
            }
            Map<Long, Double> scores = new HashMap<>(hits.size());
            for (RagReranker.RerankHit hit : hits) {
                if (hit == null || !Double.isFinite(hit.score())) {
                    log.warn("reranker 返回非法分数，回退 RRF");
                    return Map.of();
                }
                if (scores.put(hit.chunkId(), hit.score()) != null) {
                    log.warn("reranker 返回重复 chunkId={}，回退 RRF", hit.chunkId());
                    return Map.of();
                }
            }
            Set<Long> expected = new HashSet<>();
            for (RagRrfFusion.FusedCandidate candidate : candidates) {
                expected.add(candidate.row().chunkId());
            }
            if (!scores.keySet().equals(expected)) {
                log.warn("reranker 返回的 chunkId 与候选不一致，回退 RRF");
                return Map.of();
            }
            return scores;
        } catch (RuntimeException e) {
            log.warn("reranker 推理失败，回退 RRF: {}", e.getMessage());
            return Map.of();
        }
    }

    private RetrievedChunk toRetrieved(String mode, RankedCandidate item) {
        RagRrfFusion.FusedCandidate candidate = item.candidate();
        RagChunkSearchRow row = candidate.row();
        String url = row.canonicalUrl() == null || row.canonicalUrl().isBlank()
                ? "/article/" + row.sourceId() : row.canonicalUrl();
        return new RetrievedChunk(row.chunkId(), row.sourceId(), row.title(), row.headingPath(),
                row.chunkText(), excerpt(row.chunkText(), 180), item.finalScore(), url,
                candidate.vectorScore(), candidate.lexicalScore(), candidate.rrfScore(),
                item.rerankScore(), candidate.vectorRank(), candidate.lexicalRank(), mode);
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

    private record RankedCandidate(RagRrfFusion.FusedCandidate candidate, double finalScore, Double rerankScore) {
    }
}
