package spring.ai.example.spring_ai_demo.rag.rerank;

import java.util.List;

/**
 * 检索候选重排器。实现可以选择本地 cross-encoder 或受控的远程 rerank 服务。
 */
public interface RagReranker extends AutoCloseable {

    /** 当前实例能否实际执行重排；缺失模型时返回 false。 */
    boolean isAvailable();

    /** 当前模型的可读标识，用于日志和体检。 */
    String modelId();

    /**
     * 对候选返回与输入同顺序的分数。分数越高越相关；失败时返回空让上层回退。
     */
    List<RerankHit> rerank(String query, List<RerankDocument> documents);

    @Override
    default void close() {
    }

    record RerankDocument(long chunkId, String title, String headingPath, String text) {
    }

    record RerankHit(long chunkId, double score) {
    }

    static RagReranker disabled() {
        return new RagReranker() {
            @Override
            public boolean isAvailable() {
                return false;
            }

            @Override
            public String modelId() {
                return "disabled";
            }

            @Override
            public List<RerankHit> rerank(String query, List<RerankDocument> documents) {
                return List.of();
            }
        };
    }
}
