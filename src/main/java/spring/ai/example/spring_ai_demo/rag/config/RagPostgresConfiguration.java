package spring.ai.example.spring_ai_demo.rag.config;

import com.zaxxer.hikari.HikariDataSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import spring.ai.example.spring_ai_demo.rag.repository.RagPostgresStore;

import java.nio.charset.StandardCharsets;

/**
 * RAG PostgreSQL 连接池。连接池是局部对象，只通过 RagPostgresStore 注入 RAG 仓储；
 * 不把 DataSource 暴露成 Bean，从而保留 Spring Boot 为 MySQL 自动配置的数据源与事务管理器。
 */
@Configuration
public class RagPostgresConfiguration {

    @Bean(destroyMethod = "close")
    public RagPostgresStore ragPostgresStore(RagPostgresProperties properties,
                                             RagEmbeddingProperties embeddingProperties,
                                             ResourceLoader resourceLoader) {
        HikariDataSource dataSource = new HikariDataSource();
        dataSource.setPoolName(properties.getPoolName());
        dataSource.setJdbcUrl(properties.getUrl());
        dataSource.setUsername(properties.getUsername());
        dataSource.setPassword(properties.getPassword());
        dataSource.setDriverClassName(properties.getDriverClassName());
        dataSource.setMaximumPoolSize(properties.getMaximumPoolSize());
        dataSource.setMinimumIdle(properties.getMinimumIdle());
        dataSource.setConnectionTimeout(properties.getConnectionTimeoutMs());
        if (properties.getHnswEfSearch() > 0) {
            dataSource.setConnectionInitSql("SET hnsw.ef_search = " + properties.getHnswEfSearch());
        }

        RagPostgresStore store = new RagPostgresStore(dataSource);
        try {
            if (properties.isInitializeSchema()) {
                Resource resource = resourceLoader.getResource(properties.getSchemaLocation());
                String template = new String(resource.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                int dimension = embeddingProperties.getDimension();
                String sql = template.replace("{{embedding_dimension}}", String.valueOf(dimension));
                store.initializeSchema(sql, dimension);
            }
        } catch (Exception e) {
            store.close();
            if (e instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            throw new IllegalStateException("读取 PostgreSQL RAG schema 失败: " + properties.getSchemaLocation(), e);
        }
        return store;
    }
}
