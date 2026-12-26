package spring.ai.example.spring_ai_demo.rag.repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import spring.ai.example.spring_ai_demo.rag.embedding.RagVectors;
import spring.ai.example.spring_ai_demo.rag.model.RagChunk;
import spring.ai.example.spring_ai_demo.rag.model.RagChunkSearchRow;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

/**
 * rag_chunk / rag_chunk_embedding 的持久化与向量读取。
 *
 * <p>写入使用“按 document 整体替换”：先删旧 chunks（FK 级联删旧 embedding），再插入新 chunks 和向量。
 * 整段操作在同一个事务里，读取方不会看到“新 chunk 配旧向量”的中间态。
 */
@Repository
@RequiredArgsConstructor
public class RagChunkRepository {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public long countAll() {
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM rag_chunk", Long.class);
        return count == null ? 0L : count;
    }

    public long countByDocument(long documentId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM rag_chunk WHERE document_id = ?", Long.class, documentId);
        return count == null ? 0L : count;
    }

    public long countEmbeddingsByModel(String model) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM rag_chunk_embedding WHERE model = ?", Long.class, model);
        return count == null ? 0L : count;
    }

    public long countAllEmbeddings() {
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM rag_chunk_embedding", Long.class);
        return count == null ? 0L : count;
    }

    public List<Long> findDocumentIdsWithMissingEmbedding(String model) {
        return jdbcTemplate.query(
                "SELECT DISTINCT c.document_id FROM rag_chunk c " +
                        "LEFT JOIN rag_chunk_embedding e ON e.chunk_id = c.id AND e.model = ? " +
                        "WHERE e.chunk_id IS NULL ORDER BY c.document_id",
                (rs, rowNum) -> rs.getLong(1), model);
    }

    /**
     * 判断文档的每个 chunk 是否都有指定模型的向量；没有 chunk 的文档视为未完成索引。
     */
    public boolean isDocumentIndexed(long documentId, String model) {
        Long total = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM rag_chunk WHERE document_id = ?", Long.class, documentId);
        if (total == null || total == 0) {
            return false;
        }
        Long embedded = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM rag_chunk c JOIN rag_chunk_embedding e " +
                        "ON e.chunk_id = c.id AND e.model = ? WHERE c.document_id = ?",
                Long.class, model, documentId);
        return embedded != null && embedded.longValue() == total.longValue();
    }

    @Transactional
    public void replaceChunks(long documentId, String sourceType, long sourceId, List<RagChunk> chunks,
                              List<float[]> vectors, String model, Instant now) {
        if (chunks.size() != vectors.size()) {
            throw new IllegalArgumentException("chunk 数量与 embedding 数量不一致");
        }
        jdbcTemplate.update("DELETE FROM rag_chunk WHERE document_id = ?", documentId);
        if (chunks.isEmpty()) {
            return;
        }
        LocalDateTime dbTime = LocalDateTime.ofInstant(now, ZoneOffset.UTC);
        for (RagChunk chunk : chunks) {
            jdbcTemplate.update(
                    "INSERT INTO rag_chunk (document_id, source_type, source_id, chunk_index, title, " +
                            "heading_path, chunk_text, char_count, content_hash, created_at, updated_at) " +
                            "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    documentId, sourceType, sourceId, chunk.chunkIndex(), chunk.title(),
                    String.join(" > ", chunk.headingPath()), chunk.text(), chunk.charCount(),
                    chunk.contentHash(), dbTime, dbTime);
        }
        List<Long> chunkIds = jdbcTemplate.queryForList(
                "SELECT id FROM rag_chunk WHERE document_id = ? ORDER BY chunk_index", Long.class, documentId);
        if (chunkIds.size() != chunks.size()) {
            throw new IllegalStateException("chunk 写入条数不一致: 期望 " + chunks.size() + "，实际 " + chunkIds.size());
        }
        for (int i = 0; i < chunks.size(); i++) {
            float[] vector = vectors.get(i);
            if (vector == null || vector.length == 0) {
                throw new IllegalStateException("embedding 返回了空向量，chunkIndex=" + i);
            }
            jdbcTemplate.update(
                    "INSERT INTO rag_chunk_embedding (chunk_id, model, dimension, vector_json, created_at) " +
                            "VALUES (?, ?, ?, ?, ?)",
                    chunkIds.get(i), model, vector.length, RagVectors.toJson(vector), dbTime);
        }
    }

    /**
     * 只加载“当前模型向量齐全”的 PUBLIC 文档。向量维度不一致的行也保留在库里，但会在相似度计算时被跳过。
     */
    public List<RagChunkSearchRow> findSearchableRows(String model) {
        return jdbcTemplate.query(
                "SELECT c.id AS chunk_id, c.document_id, c.source_type, c.source_id, c.title, " +
                        "c.heading_path, c.chunk_text, d.canonical_url, e.vector_json " +
                        "FROM rag_chunk c " +
                        "JOIN rag_document d ON d.id = c.document_id " +
                        "JOIN rag_chunk_embedding e ON e.chunk_id = c.id AND e.model = ? " +
                        "WHERE d.visibility = 'PUBLIC' ORDER BY c.id",
                (rs, rowNum) -> new RagChunkSearchRow(
                        rs.getLong("chunk_id"),
                        rs.getLong("document_id"),
                        rs.getString("source_type"),
                        rs.getLong("source_id"),
                        rs.getString("title"),
                        rs.getString("heading_path"),
                        rs.getString("chunk_text"),
                        rs.getString("canonical_url"),
                        readVector(rs.getString("vector_json"))),
                model);
    }

    private float[] readVector(String json) {
        try {
            float[] vector = objectMapper.readValue(json, float[].class);
            return vector == null ? new float[0] : vector;
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("rag_chunk_embedding.vector_json 解析失败", e);
        }
    }
}
