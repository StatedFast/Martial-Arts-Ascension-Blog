package spring.ai.example.spring_ai_demo.rag.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import spring.ai.example.spring_ai_demo.rag.embedding.LocalHashingEmbeddingClient;
import spring.ai.example.spring_ai_demo.rag.embedding.OpenAiCompatibleEmbeddingClient;
import spring.ai.example.spring_ai_demo.rag.embedding.RagEmbeddingClient;

import java.util.Locale;

@Configuration
public class RagEmbeddingConfiguration {

    @Bean
    public RagEmbeddingClient ragEmbeddingClient(RagEmbeddingProperties properties, ObjectMapper objectMapper) {
        String provider = properties.getProvider() == null
                ? "local" : properties.getProvider().trim().toLowerCase(Locale.ROOT);
        return switch (provider) {
            case "local" -> new LocalHashingEmbeddingClient(properties.getDimension());
            case "openai", "openai-compatible" -> new OpenAiCompatibleEmbeddingClient(properties, objectMapper);
            default -> throw new IllegalStateException("不支持的 rag.embedding.provider: " + properties.getProvider()
                    + "，只能是 local 或 openai");
        };
    }
}
