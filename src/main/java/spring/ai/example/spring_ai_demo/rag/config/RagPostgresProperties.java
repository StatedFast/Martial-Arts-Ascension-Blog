package spring.ai.example.spring_ai_demo.rag.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * RAG 专用 PostgreSQL 连接池配置。
 *
 * <p>博客源数据仍由 Spring Boot 默认的 MySQL 数据源管理；RAG 的向量和派生表走这套独立连接池，
 * 两套连接的生命周期、事务和故障互不影响。
 */
@Component
@ConfigurationProperties(prefix = "rag.postgres")
@Getter
@Setter
public class RagPostgresProperties {

    private String url = "jdbc:postgresql://localhost:5433/blog_rag";
    private String username = "postgres";
    private String password = "";
    private String driverClassName = "org.postgresql.Driver";
    private int maximumPoolSize = 10;
    private int minimumIdle = 1;
    private long connectionTimeoutMs = 10000;
    private String poolName = "rag-postgres";

    /** 为 true 时启动会执行 schema-location；生产可关闭并由 DBA 预先建表。 */
    private boolean initializeSchema = true;
    private String schemaLocation = "classpath:db/rag-postgres-schema.sql";

    /**
     * HNSW 候选队列大小。每连接执行一次 SET，不会跨数据源污染 MySQL。
     * pgvector 0.6.x 默认 40，调大后过滤条件存在时召回更稳，代价是查询略慢。
     */
    private int hnswEfSearch = 100;
}
