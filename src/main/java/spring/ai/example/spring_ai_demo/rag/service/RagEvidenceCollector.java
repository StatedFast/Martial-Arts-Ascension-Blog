package spring.ai.example.spring_ai_demo.rag.service;

import spring.ai.example.spring_ai_demo.rag.model.RetrievedChunk;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 单次 AI 请求内的证据编号表。
 *
 * <p>主检索片段先占 [1]..[n]。工具 getArticleDetail 再检索出的片段通过 register
 * 追加为 [n+1]..，最终 sources 与模型引用的编号都来自同一个 collector，避免
 * “工具结果自编号、接口来源却对不上”的问题。chunkId 是编号去重的键。</p>
 */
public class RagEvidenceCollector {

    private final List<RetrievedChunk> chunks = new ArrayList<>();
    private final Map<Long, Integer> indices = new HashMap<>();

    public RagEvidenceCollector(List<RetrievedChunk> initialChunks) {
        if (initialChunks != null) {
            for (RetrievedChunk chunk : initialChunks) {
                add(chunk);
            }
        }
    }

    /**
     * @return 按传入顺序排列的“全局编号（从 1 开始）+ 片段”。重复片段返回已有编号。
     */
    public synchronized List<NumberedEvidence> register(List<RetrievedChunk> additions) {
        if (additions == null || additions.isEmpty()) {
            return List.of();
        }
        List<NumberedEvidence> result = new ArrayList<>(additions.size());
        for (RetrievedChunk chunk : additions) {
            int index = add(chunk);
            result.add(new NumberedEvidence(index + 1, chunk));
        }
        return List.copyOf(result);
    }

    public synchronized List<RetrievedChunk> chunks() {
        return List.copyOf(chunks);
    }

    public synchronized int size() {
        return chunks.size();
    }

    private int add(RetrievedChunk chunk) {
        Integer existing = indices.get(chunk.chunkId());
        if (existing != null) {
            return existing;
        }
        chunks.add(chunk);
        int index = chunks.size() - 1;
        indices.put(chunk.chunkId(), index);
        return index;
    }

    public record NumberedEvidence(int index, RetrievedChunk chunk) {
    }
}
