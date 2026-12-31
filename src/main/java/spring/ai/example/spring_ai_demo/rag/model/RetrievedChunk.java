package spring.ai.example.spring_ai_demo.rag.model;

/**
 * 检索后的片段，序号/引用在进入 prompt 时按排序后的顺序赋予。
 */
public record RetrievedChunk(
        long chunkId,
        long articleId,
        String title,
        String headingPath,
        String text,
        String excerpt,
        double score,
        String url,
        Double vectorScore,
        Double lexicalScore,
        Double rrfScore,
        Double rerankScore,
        Integer vectorRank,
        Integer lexicalRank,
        String retrievalMode
) {
    /**
     * 兼容只关心最终分数的调用方/测试。新的检索流水线会填充各阶段分数与名次。
     */
    public RetrievedChunk(long chunkId, long articleId, String title, String headingPath, String text,
                          String excerpt, double score, String url) {
        this(chunkId, articleId, title, headingPath, text, excerpt, score, url,
                null, null, null, null, null, null, "legacy");
    }
}
