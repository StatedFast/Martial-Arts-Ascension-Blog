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
        String url
) {
}
