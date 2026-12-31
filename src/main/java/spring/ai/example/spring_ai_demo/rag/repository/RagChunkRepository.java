package spring.ai.example.spring_ai_demo.rag.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import spring.ai.example.spring_ai_demo.rag.embedding.RagVectors;
import spring.ai.example.spring_ai_demo.rag.model.RagChunk;
import spring.ai.example.spring_ai_demo.rag.model.RagChunkSearchRow;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

/**
 * rag_chunk / rag_chunk_embedding 的持久化与向量读取。
 *
 * <p>写入使用“按 document 整体替换”：先删旧 chunks（FK 级联删旧 embedding），再插入新 chunks 和向量。
 * 整段操作在 RAG PostgreSQL 的同一个事务里，读取方不会看到“新 chunk 配旧向量”的中间态。
 *
 * <p>embedding 存为 pgvector 的 vector 类型。检索时把余弦距离的计算和 ORDER BY 下推到数据库，
 * 让 HNSW 索引可用；Java 只负责阈值、每篇限流和最终 topK。
 */
@Repository
@RequiredArgsConstructor
public class RagChunkRepository {

    private final RagPostgresStore ragStore;

    private JdbcTemplate jdbc() {
        return ragStore.jdbcTemplate();
    }

    public long countAll() {
        Long count = jdbc().queryForObject("SELECT COUNT(*) FROM rag_chunk", Long.class);
        return count == null ? 0L : count;
    }

    public long countByDocument(long documentId) {
        Long count = jdbc().queryForObject(
                "SELECT COUNT(*) FROM rag_chunk WHERE document_id = ?", Long.class, documentId);
        return count == null ? 0L : count;
    }

    public long countEmbeddingsByModel(String model) {
        Long count = jdbc().queryForObject(
                "SELECT COUNT(*) FROM rag_chunk_embedding WHERE model = ?", Long.class, model);
        return count == null ? 0L : count;
    }

    public long countAllEmbeddings() {
        Long count = jdbc().queryForObject("SELECT COUNT(*) FROM rag_chunk_embedding", Long.class);
        return count == null ? 0L : count;
    }

    public List<Long> findDocumentIdsWithMissingEmbedding(String model) {
        return jdbc().query(
                "SELECT DISTINCT c.document_id FROM rag_chunk c " +
                        "LEFT JOIN rag_chunk_embedding e ON e.chunk_id = c.id AND e.model = ? " +
                        "WHERE e.chunk_id IS NULL ORDER BY c.document_id",
                (rs, rowNum) -> rs.getLong(1), model);
    }

    /**
     * 判断文档的每个 chunk 是否都有指定模型的向量；没有 chunk 的文档视为未完成索引。
     */
    public boolean isDocumentIndexed(long documentId, String model) {
        Long total = jdbc().queryForObject(
                "SELECT COUNT(*) FROM rag_chunk WHERE document_id = ?", Long.class, documentId);
        if (total == null || total == 0) {
            return false;
        }
        Long embedded = jdbc().queryForObject(
                "SELECT COUNT(*) FROM rag_chunk c JOIN rag_chunk_embedding e " +
                        "ON e.chunk_id = c.id AND e.model = ? WHERE c.document_id = ?",
                Long.class, model, documentId);
        return embedded != null && embedded.longValue() == total.longValue();
    }

    public void replaceChunks(long documentId, String sourceType, long sourceId, List<RagChunk> chunks,
                              List<float[]> vectors, String model, Instant now) {
        if (chunks.size() != vectors.size()) {
            throw new IllegalArgumentException("chunk 数量与 embedding 数量不一致");
        }
        ragStore.inTransaction(() -> replaceChunksInTransaction(
                documentId, sourceType, sourceId, chunks, vectors, model, now));
    }

    private void replaceChunksInTransaction(long documentId, String sourceType, long sourceId,
                                            List<RagChunk> chunks, List<float[]> vectors, String model, Instant now) {
        JdbcTemplate jdbc = jdbc();
        jdbc.update("DELETE FROM rag_chunk WHERE document_id = ?", documentId);
        if (chunks.isEmpty()) {
            return;
        }
        LocalDateTime dbTime = LocalDateTime.ofInstant(now, ZoneOffset.UTC);
        for (RagChunk chunk : chunks) {
            jdbc.update(
                    "INSERT INTO rag_chunk (document_id, source_type, source_id, chunk_index, title, " +
                            "heading_path, chunk_text, char_count, content_hash, created_at, updated_at) " +
                            "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    documentId, sourceType, sourceId, chunk.chunkIndex(), chunk.title(),
                    String.join(" > ", chunk.headingPath()), chunk.text(), chunk.charCount(),
                    chunk.contentHash(), dbTime, dbTime);
        }
        List<Long> chunkIds = jdbc.queryForList(
                "SELECT id FROM rag_chunk WHERE document_id = ? ORDER BY chunk_index", Long.class, documentId);
        if (chunkIds.size() != chunks.size()) {
            throw new IllegalStateException("chunk 写入条数不一致: 期望 " + chunks.size() + "，实际 " + chunkIds.size());
        }
        for (int i = 0; i < chunks.size(); i++) {
            float[] vector = vectors.get(i);
            if (vector == null || vector.length == 0) {
                throw new IllegalStateException("embedding 返回了空向量，chunkIndex=" + i);
            }
            jdbc.update(
                    "INSERT INTO rag_chunk_embedding (chunk_id, model, dimension, embedding, created_at) " +
                            "VALUES (?, ?, ?, CAST(? AS vector), ?)",
                    chunkIds.get(i), model, vector.length, RagVectors.toJson(vector), dbTime);
        }
    }

    /**
     * 在 PostgreSQL/pgvector 中做带过滤的近似向量检索，返回按余弦相似度从高到低的候选。
     *
     * <p>WHERE 在数据库端先限制 PUBLIC 与当前模型/维度，再通过 HNSW 的余弦距离运算排序。
     * 相似度统一用 1 - cosine_distance；候选池会大于最终 topK，留给 Java 再做阈值、每篇限流。
     */
    public List<RagChunkSearchRow> searchSimilar(String model, float[] queryVector, int limit) {
        if (queryVector == null || queryVector.length == 0 || limit <= 0) {
            return List.of();
        }
        String sql = "SELECT c.id AS chunk_id, c.document_id, c.source_type, c.source_id, c.title, " +
                        "c.heading_path, c.chunk_text, d.canonical_url, " +
                        "1 - (e.embedding <=> CAST(? AS vector)) AS score " +
                        "FROM rag_chunk c " +
                        "JOIN rag_document d ON d.id = c.document_id " +
                        "JOIN rag_chunk_embedding e ON e.chunk_id = c.id " +
                        "WHERE d.visibility = 'PUBLIC' AND e.model = ? AND e.dimension = ? " +
                        "ORDER BY e.embedding <=> CAST(? AS vector) LIMIT ?";
        String queryLiteral = RagVectors.toJson(queryVector);
        return jdbc().query(sql,
                (rs, rowNum) -> new RagChunkSearchRow(
                        rs.getLong("chunk_id"),
                        rs.getLong("document_id"),
                        rs.getString("source_type"),
                        rs.getLong("source_id"),
                        rs.getString("title"),
                        rs.getString("heading_path"),
                        rs.getString("chunk_text"),
                        rs.getString("canonical_url"),
                        rs.getDouble("score")),
                queryLiteral, model, queryVector.length, queryLiteral, limit);
    }

    /**
     * 读取所有 PUBLIC chunk，供 Java 内存 BM25 召回。只取检索需要的字段，不含 blocks 等大字段。
     * score 字段对词法召回没有含义，固定为 0。
     */
    public List<RagChunkSearchRow> findAllPublicChunks() {
        String sql = "SELECT c.id AS chunk_id, c.document_id, c.source_type, c.source_id, c.title, " +
                "c.heading_path, c.chunk_text, d.canonical_url " +
                "FROM rag_chunk c " +
                "JOIN rag_document d ON d.id = c.document_id " +
                "WHERE d.visibility = 'PUBLIC' " +
                "ORDER BY c.document_id, c.chunk_index";
        return jdbc().query(sql,
                (rs, rowNum) -> new RagChunkSearchRow(
                        rs.getLong("chunk_id"),
                        rs.getLong("document_id"),
                        rs.getString("source_type"),
                        rs.getLong("source_id"),
                        rs.getString("title"),
                        rs.getString("heading_path"),
                        rs.getString("chunk_text"),
                        rs.getString("canonical_url"),
                        0.0));
    }
}
