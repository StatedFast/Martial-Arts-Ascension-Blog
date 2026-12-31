package spring.ai.example.spring_ai_demo.rag.retrieval;

import spring.ai.example.spring_ai_demo.rag.model.RagChunkSearchRow;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reciprocal Rank Fusion：两个召回通道各自只提供名次，不要求余弦分数和 BM25 分数量纲一致。
 */
public final class RagRrfFusion {

    private RagRrfFusion() {
    }

    public static List<FusedCandidate> fuse(List<VectorHit> vectorHits,
                                            List<RagBm25Ranker.LexicalHit> lexicalHits,
                                            int k, double vectorWeight, double lexicalWeight) {
        int safeK = Math.max(1, k);
        double vWeight = Math.max(0.0, vectorWeight);
        double lWeight = Math.max(0.0, lexicalWeight);
        Map<Long, MutableCandidate> candidates = new LinkedHashMap<>();

        if (vWeight > 0) {
            for (int i = 0; i < vectorHits.size(); i++) {
                VectorHit hit = vectorHits.get(i);
                int rank = i + 1;
                MutableCandidate candidate = candidates.computeIfAbsent(hit.row().chunkId(),
                        ignored -> new MutableCandidate(hit.row()));
                candidate.vectorScore = hit.score();
                candidate.vectorRank = rank;
                candidate.rrfScore += vWeight / (safeK + rank);
            }
        }
        if (lWeight > 0) {
            for (int i = 0; i < lexicalHits.size(); i++) {
                RagBm25Ranker.LexicalHit hit = lexicalHits.get(i);
                int rank = i + 1;
                MutableCandidate candidate = candidates.computeIfAbsent(hit.row().chunkId(),
                        ignored -> new MutableCandidate(hit.row()));
                candidate.lexicalScore = hit.score();
                candidate.lexicalRank = rank;
                candidate.rrfScore += lWeight / (safeK + rank);
            }
        }

        List<FusedCandidate> fused = new ArrayList<>(candidates.size());
        for (MutableCandidate candidate : candidates.values()) {
            fused.add(new FusedCandidate(candidate.row, candidate.vectorScore, candidate.lexicalScore,
                    candidate.vectorRank, candidate.lexicalRank, candidate.rrfScore));
        }
        fused.sort(Comparator.comparingDouble(FusedCandidate::rrfScore).reversed()
                .thenComparingInt(RagRrfFusion::bestRank)
                .thenComparingLong(candidate -> candidate.row().chunkId()));
        return List.copyOf(fused);
    }

    private static int bestRank(FusedCandidate candidate) {
        int best = Integer.MAX_VALUE;
        if (candidate.vectorRank() != null) {
            best = Math.min(best, candidate.vectorRank());
        }
        if (candidate.lexicalRank() != null) {
            best = Math.min(best, candidate.lexicalRank());
        }
        return best;
    }

    public record VectorHit(RagChunkSearchRow row, double score) {
    }

    public record FusedCandidate(RagChunkSearchRow row, Double vectorScore, Double lexicalScore,
                                 Integer vectorRank, Integer lexicalRank, Double rrfScore) {
    }

    private static final class MutableCandidate {
        private final RagChunkSearchRow row;
        private Double vectorScore;
        private Double lexicalScore;
        private Integer vectorRank;
        private Integer lexicalRank;
        private double rrfScore;

        private MutableCandidate(RagChunkSearchRow row) {
            this.row = row;
        }
    }
}
