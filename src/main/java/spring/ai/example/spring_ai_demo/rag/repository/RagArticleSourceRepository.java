package spring.ai.example.spring_ai_demo.rag.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import spring.ai.example.spring_ai_demo.rag.model.ArticleSourceRecord;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 只读源库 blog_article + blog_user 的采集投影。
 *
 * <p>这里刻意不使用 MyBatis-Plus 的实体 / 逻辑删除拦截器：跨表采集需要自己写出
 * deleted=0 / status=1 条件，避免“看起来查了所有文章，实际把草稿也送进知识库”。
 */
@Repository
@RequiredArgsConstructor
public class RagArticleSourceRepository {

    private static final String SELECT_COLUMNS =
            "SELECT a.id, a.title, a.content, a.summary, a.author_id, " +
            "       COALESCE(NULLIF(TRIM(u.nickname), ''), u.username) AS author_name, " +
            "       a.category, a.tags, a.status, a.deleted, a.create_time, a.update_time " +
            "FROM blog_article a " +
            "LEFT JOIN blog_user u ON u.id = a.author_id ";

    private static final RowMapper<ArticleSourceRecord> ROW_MAPPER = (rs, rowNum) -> mapRow(rs);

    private final JdbcTemplate jdbcTemplate;

    /**
     * 全量对账使用：仅当前“已发布且未删除”的文章。按主键游标分页，避免一次把所有正文读进内存。
     */
    public List<ArticleSourceRecord> scanPublishedAfter(long afterId, int limit) {
        return jdbcTemplate.query(
                SELECT_COLUMNS +
                        "WHERE a.deleted = 0 AND a.status = 1 AND a.id > ? " +
                        "ORDER BY a.id ASC LIMIT ?",
                ROW_MAPPER, afterId, limit);
    }

    /**
     * 增量变化使用：包含草稿、逻辑删除的文章，服务层据此删除对应的知识库记录。
     *
     * <p>按 (update_time, id) 游标分页；等价于“大于等于起点”且没有重复。
     *
     * <p>注意：这里只捕获 update_time 已更新的状态变化。如果历史数据存在“状态/删除标记改了
     * 但 update_time 没变”的写入路径，需要修复写入方；每日全量对账会兜底清理这类脏数据。
     */
    public List<ArticleSourceRecord> scanChangedSince(LocalDateTime since,
                                                      LocalDateTime afterTime,
                                                      long afterId,
                                                      int limit) {
        return jdbcTemplate.query(
                SELECT_COLUMNS +
                        "WHERE a.update_time >= ? " +
                        "  AND (a.update_time > ? OR (a.update_time = ? AND a.id > ?)) " +
                        "ORDER BY a.update_time ASC, a.id ASC LIMIT ?",
                ROW_MAPPER, since, afterTime, afterTime, afterId, limit);
    }

    public long countPublished() {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM blog_article WHERE deleted = 0 AND status = 1", Long.class);
        return count == null ? 0L : count;
    }

    private static ArticleSourceRecord mapRow(ResultSet rs) throws SQLException {
        ArticleSourceRecord record = new ArticleSourceRecord();
        record.setId(rs.getLong("id"));
        record.setTitle(rs.getString("title"));
        record.setContent(rs.getString("content"));
        record.setSummary(rs.getString("summary"));
        long authorId = rs.getLong("author_id");
        record.setAuthorId(rs.wasNull() ? null : authorId);
        record.setAuthorName(rs.getString("author_name"));
        record.setCategory(rs.getString("category"));
        record.setTags(rs.getString("tags"));
        record.setStatus((Integer) rs.getObject("status"));
        record.setDeleted((Integer) rs.getObject("deleted"));
        record.setCreateTime(rs.getObject("create_time", LocalDateTime.class));
        record.setUpdateTime(rs.getObject("update_time", LocalDateTime.class));
        return record;
    }
}
