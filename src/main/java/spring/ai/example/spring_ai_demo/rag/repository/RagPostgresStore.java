package spring.ai.example.spring_ai_demo.rag.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;

/**
 * RAG 专用 PostgreSQL 连接、JdbcTemplate 与本地事务。
 *
 * <p>刻意不实现 DataSource / JdbcOperations 接口，也不注册为 Spring 的 DataSource Bean：
 * Spring Boot 的默认数据源和 MyBatis 仍只绑定 MySQL，避免自动配置出现两个候选而回退。
 */
public class RagPostgresStore implements AutoCloseable {

    private final org.springframework.jdbc.datasource.DataSourceTransactionManager transactionManager;
    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;

    public RagPostgresStore(DataSource dataSource) {
        this.jdbcTemplate = new JdbcTemplate(dataSource);
        this.transactionManager = new DataSourceTransactionManager(dataSource);
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public JdbcTemplate jdbcTemplate() {
        return jdbcTemplate;
    }

    /**
     * 在 RAG 的 PostgreSQL 事务中执行。不能直接给仓储方法加普通 @Transactional：
     * 那会绑定到默认 MySQL 事务管理器，PostgreSQL 就失去了“删除旧 chunk + 写入新向量”的原子性。
     */
    public void inTransaction(Runnable action) {
        transactionTemplate.executeWithoutResult(status -> action.run());
    }

    public void initializeSchema(String sql, int embeddingDimension) {
        if (embeddingDimension < 1 || embeddingDimension > 2000) {
            throw new IllegalArgumentException("rag.embedding.dimension 必须在 1 到 2000 之间"
                    + "（pgvector HNSW 索引上限为 2000 维），当前=" + embeddingDimension);
        }
        jdbcTemplate.execute("CREATE EXTENSION IF NOT EXISTS vector");
        String existingType = jdbcTemplate.query(
                "SELECT format_type(a.atttypid, a.atttypmod) " +
                        "FROM pg_attribute a " +
                        "WHERE a.attrelid = to_regclass('public.rag_chunk_embedding') " +
                        "AND a.attname = 'embedding' AND NOT a.attisdropped",
                rs -> rs.next() ? rs.getString(1) : null);
        String expectedType = "vector(" + embeddingDimension + ")";
        if (existingType != null && !existingType.equals(expectedType)) {
            throw new IllegalStateException("PostgreSQL 中 rag_chunk_embedding.embedding 当前是 "
                    + existingType + "，但配置的 rag.embedding.dimension=" + embeddingDimension
                    + "；请先备份并重建 RAG 向量表，或把维度改回 " + existingType
                    + "（不要把两种维度的向量直接写入同一个 HNSW 索引）");
        }
        ResourceDatabasePopulator populator = new ResourceDatabasePopulator(
                new ByteArrayResource(sql.getBytes(StandardCharsets.UTF_8)));
        populator.setSqlScriptEncoding(StandardCharsets.UTF_8.name());
        populator.execute(jdbcTemplate.getDataSource());
    }

    @Override
    public void close() {
        if (transactionManager.getDataSource() instanceof AutoCloseable closeable) {
            try {
                closeable.close();
            } catch (Exception ignored) {
                // 关闭连接池时的异常不再影响应用退出
            }
        }
    }
}
