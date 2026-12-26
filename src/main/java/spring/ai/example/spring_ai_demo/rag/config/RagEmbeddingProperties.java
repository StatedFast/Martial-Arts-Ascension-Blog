package spring.ai.example.spring_ai_demo.rag.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 向量化配置。默认 local 使用哈希词法向量，零密钥、零外部依赖，适合本地演示和面试讲解；
 * 生产环境可切换 provider=openai（任何 OpenAI 兼容 /embeddings 端点）来获得语义向量。
 */
@Component
@ConfigurationProperties(prefix = "rag.embedding")
@Getter
@Setter
public class RagEmbeddingProperties {

    /** local 或 openai。 */
    private String provider = "local";

    /** local 哈希向量维度。 */
    private int dimension = 384;

    /** OpenAI 兼容 embedding 模型名，仅 provider=openai 时使用。 */
    private String model = "text-embedding-3-small";

    /** OpenAI 兼容 base-url；代码会在后面拼 /embeddings。 */
    private String baseUrl = "https://api.openai.com/v1";

    /** 通过环境变量 RAG_EMBEDDING_API_KEY 注入，不写死在源码里。 */
    private String apiKey = "";

    /** 一次 HTTP 请求批量送多少条文本。 */
    private int batchSize = 32;

    private int timeoutSeconds = 30;
}
