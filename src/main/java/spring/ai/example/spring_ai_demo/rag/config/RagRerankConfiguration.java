package spring.ai.example.spring_ai_demo.rag.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import spring.ai.example.spring_ai_demo.rag.rerank.OnnxBgeRagReranker;
import spring.ai.example.spring_ai_demo.rag.rerank.RagReranker;

import java.util.Locale;

@Configuration
@Slf4j
public class RagRerankConfiguration {

    @Bean(destroyMethod = "close")
    public RagReranker ragReranker(RagRerankProperties properties) {
        if (!properties.isEnabled()) {
            log.info("RAG reranker 已关闭，检索将使用融合分数");
            return RagReranker.disabled();
        }
        String provider = properties.getProvider() == null
                ? "local-onnx" : properties.getProvider().trim().toLowerCase(Locale.ROOT);
        return switch (provider) {
            case "local-onnx" -> new OnnxBgeRagReranker(properties);
            case "none", "disabled" -> RagReranker.disabled();
            default -> throw new IllegalStateException("不支持的 rag.rerank.provider: " + properties.getProvider()
                    + "，只能是 local-onnx 或 none");
        };
    }
}
