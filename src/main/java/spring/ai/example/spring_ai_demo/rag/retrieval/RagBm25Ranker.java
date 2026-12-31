package spring.ai.example.spring_ai_demo.rag.retrieval;

import org.springframework.stereotype.Component;
import spring.ai.example.spring_ai_demo.rag.model.RagChunkSearchRow;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 对 PUBLIC chunk 做内存 BM25 召回。当前博客只有几十到几百个 chunk，按请求扫描足够简单；
 * 语料扩大后可替换为 PostgreSQL 全文索引/外部搜索引擎，而无需改变上层 RRF 与 rerank。
 */
@Component
public class RagBm25Ranker {

    private static final double K1 = 1.5;
    private static final double B = 0.75;

    private final RagBm25Tokenizer tokenizer = new RagBm25Tokenizer();

    public List<LexicalHit> rank(String query, List<RagChunkSearchRow> documents, int limit) {
        if (query == null || query.isBlank() || documents == null || documents.isEmpty() || limit <= 0) {
            return List.of();
        }
        Set<String> queryTerms = new LinkedHashSet<>(tokenizer.tokenize(query));
        if (queryTerms.isEmpty()) {
            return List.of();
        }

        List<DocumentTerms> corpus = new ArrayList<>(documents.size());
        long totalLength = 0;
        for (RagChunkSearchRow row : documents) {
            List<String> terms = tokenizer.tokenize(searchableText(row));
            Map<String, Integer> tf = new HashMap<>();
            for (String term : terms) {
                tf.merge(term, 1, Integer::sum);
            }
            corpus.add(new DocumentTerms(row, tf, terms.size()));
            totalLength += terms.size();
        }
        double avgLength = corpus.isEmpty() ? 0.0 : (double) totalLength / corpus.size();
        if (avgLength <= 0) {
            return List.of();
        }

        Map<String, Integer> df = new HashMap<>();
        for (String term : queryTerms) {
            int count = 0;
            for (DocumentTerms document : corpus) {
                if (document.tf().containsKey(term)) {
                    count++;
                }
            }
            df.put(term, count);
        }

        int documentCount = corpus.size();
        List<LexicalHit> hits = new ArrayList<>();
        for (DocumentTerms document : corpus) {
            double score = 0.0;
            for (String term : queryTerms) {
                int termFrequency = document.tf().getOrDefault(term, 0);
                if (termFrequency == 0) {
                    continue;
                }
                int documentFrequency = df.getOrDefault(term, 0);
                double idf = Math.log(1.0 + (documentCount - documentFrequency + 0.5)
                        / (documentFrequency + 0.5));
                double norm = K1 * (1.0 - B + B * document.length() / avgLength);
                score += idf * (termFrequency * (K1 + 1.0)) / (termFrequency + norm);
            }
            if (score > 0 && Double.isFinite(score)) {
                hits.add(new LexicalHit(document.row(), score));
            }
        }
        hits.sort(Comparator.comparingDouble(LexicalHit::score).reversed()
                .thenComparingLong(hit -> hit.row().chunkId()));
        return hits.size() <= limit ? List.copyOf(hits) : List.copyOf(hits.subList(0, limit));
    }

    private String searchableText(RagChunkSearchRow row) {
        return nullToEmpty(row.title()) + " " + nullToEmpty(row.headingPath()) + " " + nullToEmpty(row.chunkText());
    }

    private String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    public record LexicalHit(RagChunkSearchRow row, double score) {
    }

    private record DocumentTerms(RagChunkSearchRow row, Map<String, Integer> tf, int length) {
    }
}
