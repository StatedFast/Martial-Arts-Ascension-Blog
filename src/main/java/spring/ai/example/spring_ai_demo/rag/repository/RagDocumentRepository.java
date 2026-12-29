package spring.ai.example.spring_ai_demo.rag.repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import spring.ai.example.spring_ai_demo.rag.model.RagDocument;
import spring.ai.example.spring_ai_demo.rag.model.RagDocumentSummary;
import spring.ai.example.spring_ai_demo.rag.model.RagBlock;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * rag_document 的持久化。数据库字段时间是 UTC 的 DATETIME，领域模型用 Instant。
 */
@Repository
@RequiredArgsConstructor
public class RagDocumentRepository {

    private static final int DELETE_CHUNK_SIZE = 500;
    private static final TypeReference<List<String>> TAGS_TYPE = new TypeReference<>() { };
    private static final TypeReference<List<RagBlock>> BLOCKS_TYPE = new TypeReference<>() { };

    private final RagPostgresStore ragStore;
    private final ObjectMapper objectMapper;

    private JdbcTemplate jdbc() {
        return ragStore.jdbcTemplate();
    }

    public Optional<String> findContentHash(String sourceType, long sourceId) {
        List<String> hashes = jdbc().query(
                "SELECT content_hash FROM rag_document WHERE source_type = ? AND source_id = ?",
                (rs, rowNum) -> rs.getString(1), sourceType, sourceId);
        return hashes.stream().findFirst();
    }

    public Optional<Long> findIdBySource(String sourceType, long sourceId) {
        List<Long> ids = jdbc().query(
                "SELECT id FROM rag_document WHERE source_type = ? AND source_id = ?",
                (rs, rowNum) -> rs.getLong(1), sourceType, sourceId);
        return ids.stream().findFirst();
    }

    public void insert(RagDocument document) {
        String sql = "INSERT INTO rag_document (" +
                "source_type, source_id, title, summary, author_id, author_name, category, tags_json, " +
                "visibility, source_format, canonical_url, source_created_at, source_updated_at, " +
                "content_hash, schema_version, blocks_json, plain_text, block_count, indexed_at" +
                ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        jdbc().update(sql,
                document.getSourceType(), document.getSourceId(), document.getTitle(), document.getSummary(),
                document.getAuthorId(), document.getAuthorName(), document.getCategory(), writeJson(document.getTags()),
                document.getVisibility(), document.getSourceFormat(), document.getCanonicalUrl(),
                dbTime(document.getCreatedAt()), dbTime(document.getUpdatedAt()),
                document.getContentHash(), document.getSchemaVersion(), writeJson(document.getBlocks()),
                document.getPlainText(), document.getBlockCount(), dbTime(document.getIndexedAt()));
    }

    public void update(RagDocument document) {
        String sql = "UPDATE rag_document SET title = ?, summary = ?, author_id = ?, author_name = ?, " +
                "category = ?, tags_json = ?, visibility = ?, source_format = ?, canonical_url = ?, " +
                "source_created_at = ?, source_updated_at = ?, content_hash = ?, schema_version = ?, " +
                "blocks_json = ?, plain_text = ?, block_count = ?, indexed_at = ? " +
                "WHERE source_type = ? AND source_id = ?";
        jdbc().update(sql,
                document.getTitle(), document.getSummary(), document.getAuthorId(), document.getAuthorName(),
                document.getCategory(), writeJson(document.getTags()), document.getVisibility(),
                document.getSourceFormat(), document.getCanonicalUrl(),
                dbTime(document.getCreatedAt()), dbTime(document.getUpdatedAt()),
                document.getContentHash(), document.getSchemaVersion(), writeJson(document.getBlocks()),
                document.getPlainText(), document.getBlockCount(), dbTime(document.getIndexedAt()),
                document.getSourceType(), document.getSourceId());
    }

    /**
     * 仅增量下架路径使用：直接按源标识删除，返回实际删除行数（0 表示本来就没有）。
     */
    public int deleteBySource(String sourceType, long sourceId) {
        return jdbc().update(
                "DELETE FROM rag_document WHERE source_type = ? AND source_id = ?", sourceType, sourceId);
    }

    public List<Long> findSourceIds(String sourceType) {
        return jdbc().query(
                "SELECT source_id FROM rag_document WHERE source_type = ?",
                (rs, rowNum) -> rs.getLong(1), sourceType);
    }

    /**
     * 全量对账时删除已下架/硬删除的源文档；分块避开 IN 参数过多。
     */
    public int deleteBySourceIds(String sourceType, Collection<Long> sourceIds) {
        if (sourceIds == null || sourceIds.isEmpty()) {
            return 0;
        }
        int deleted = 0;
        List<Long> ids = new ArrayList<>(sourceIds);
        for (int from = 0; from < ids.size(); from += DELETE_CHUNK_SIZE) {
            List<Long> chunk = ids.subList(from, Math.min(from + DELETE_CHUNK_SIZE, ids.size()));
            String placeholders = String.join(",", chunk.stream().map(id -> "?").toList());
            Object[] args = new Object[chunk.size() + 1];
            args[0] = sourceType;
            for (int i = 0; i < chunk.size(); i++) {
                args[i + 1] = chunk.get(i);
            }
            deleted += jdbc().update(
                    "DELETE FROM rag_document WHERE source_type = ? AND source_id IN (" + placeholders + ")", args);
        }
        return deleted;
    }

    public List<RagDocumentSummary> findPage(int offset, int limit) {
        RowMapper<RagDocumentSummary> mapper = (rs, rowNum) -> new RagDocumentSummary(
                rs.getLong("id"),
                rs.getLong("source_id"),
                rs.getString("title"),
                rs.getString("category"),
                readTags(rs.getString("tags_json")),
                rs.getString("visibility"),
                rs.getString("source_format"),
                rs.getInt("block_count"),
                rs.getString("content_hash"),
                utcInstant(rs.getObject("indexed_at", LocalDateTime.class)));
        return jdbc().query(
                "SELECT id, source_id, title, category, tags_json, visibility, source_format, " +
                        "block_count, content_hash, indexed_at FROM rag_document " +
                        "ORDER BY indexed_at DESC, id DESC LIMIT ? OFFSET ?",
                mapper, limit, offset);
    }

    public long count() {
        Long count = jdbc().queryForObject("SELECT COUNT(*) FROM rag_document", Long.class);
        return count == null ? 0L : count;
    }

    /**
     * 为分块/向量化提供一个文档的完整内容；只用于离线构建，不直接暴露给普通 API。
     */
    public List<RagDocument> findAllDocuments() {
        return jdbc().query(
                "SELECT id, source_type, source_id, title, summary, author_id, author_name, category, " +
                        "tags_json, visibility, source_format, canonical_url, source_created_at, " +
                        "source_updated_at, content_hash, schema_version, blocks_json, plain_text, " +
                        "block_count, indexed_at FROM rag_document ORDER BY id",
                (rs, rowNum) -> RagDocument.builder()
                        .sourceType(rs.getString("source_type"))
                        .sourceId(rs.getLong("source_id"))
                        .title(rs.getString("title"))
                        .summary(rs.getString("summary"))
                        .authorId(rs.getObject("author_id", Long.class))
                        .authorName(rs.getString("author_name"))
                        .category(rs.getString("category"))
                        .tags(readTags(rs.getString("tags_json")))
                        .visibility(rs.getString("visibility"))
                        .sourceFormat(rs.getString("source_format"))
                        .canonicalUrl(rs.getString("canonical_url"))
                        .createdAt(utcInstant(rs.getObject("source_created_at", LocalDateTime.class)))
                        .updatedAt(utcInstant(rs.getObject("source_updated_at", LocalDateTime.class)))
                        .contentHash(rs.getString("content_hash"))
                        .schemaVersion(rs.getString("schema_version"))
                        .blocks(readBlocks(rs.getString("blocks_json")))
                        .plainText(rs.getString("plain_text"))
                        .blockCount(rs.getInt("block_count"))
                        .indexedAt(utcInstant(rs.getObject("indexed_at", LocalDateTime.class)))
                        .build());
    }

    private List<RagBlock> readBlocks(String json) {
        try {
            List<RagBlock> blocks = objectMapper.readValue(json, BLOCKS_TYPE);
            return blocks == null ? List.of() : blocks;
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("rag_document.blocks_json 反序列化失败", e);
        }
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("无法序列化 rag_document JSON 字段", e);
        }
    }

    private List<String> readTags(String json) {
        try {
            List<String> tags = objectMapper.readValue(json, TAGS_TYPE);
            return tags == null ? List.of() : tags;
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("rag_document.tags_json 反序列化失败", e);
        }
    }

    static LocalDateTime dbTime(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    static Instant utcInstant(LocalDateTime value) {
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }
}
