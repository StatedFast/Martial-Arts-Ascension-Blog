package spring.ai.example.spring_ai_demo.rag.model;

/**
 * pgvector 检索从数据库读出的候选行；score 是 1 - 余弦距离，范围约为 [-1, 1]。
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
        double score) {
}
