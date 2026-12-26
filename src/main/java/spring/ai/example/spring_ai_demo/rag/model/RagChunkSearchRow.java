package spring.ai.example.spring_ai_demo.rag.model;

/**
 * 向量检索从数据库读出的候选行；embedding 已从 JSON 转回 float[]。
 */
public record RagChunkSearchRow(
        long chunkId,
        long documentId,
        String sourceType,
        long sourceId,
        String title,
        String headingPath,
        String chunkText,
        String canonicalUrl,
        float[] embedding) {
}
