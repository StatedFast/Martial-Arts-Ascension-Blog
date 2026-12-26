package spring.ai.example.spring_ai_demo.rag.embedding;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class LocalHashingEmbeddingClientTest {

    @Test
    void shouldProduceDeterministicNormalizedVectors() {
        LocalHashingEmbeddingClient client = new LocalHashingEmbeddingClient(64);

        float[] first = client.embed(List.of("Spring Boot 自动配置")).get(0);
        float[] second = client.embed(List.of("Spring Boot 自动配置")).get(0);

        assertThat(client.modelId()).isEqualTo("local-hash-v4-64");
        assertThat(first).hasSize(64);
        assertThat(first).containsExactly(second);
        assertThat(norm(first)).isCloseTo(1.0, within(0.0001));
    }

    @Test
    void relatedTextShouldScoreHigherThanUnrelatedText() {
        LocalHashingEmbeddingClient client = new LocalHashingEmbeddingClient(256);
        float[] query = client.embed(List.of("Spring Boot 自动配置 原理")).get(0);
        float[] related = client.embed(List.of("Spring Boot 自动配置原理与条件装配")).get(0);
        float[] unrelated = client.embed(List.of("红烧肉的做法")).get(0);

        assertThat(RagVectors.cosine(query, related)).isGreaterThan(RagVectors.cosine(query, unrelated));
        assertThat(RagVectors.cosine(query, unrelated)).isBetween(-1.0, 1.0);
    }

    @Test
    void vectorJsonRoundTripShouldPreserveValues() throws Exception {
        float[] vector = {0.5f, -0.25f, 0.125f};
        String json = RagVectors.toJson(vector);
        float[] restored = new ObjectMapper().readValue(json, float[].class);

        assertThat(restored).containsExactly(vector);
    }

    @Test
    void blankInputShouldReturnZeroVector() {
        float[] vector = new LocalHashingEmbeddingClient(32).embed(List.of("  ")).get(0);

        assertThat(vector).containsOnly(0.0f);
        assertThat(norm(vector)).isZero();
    }

    private double norm(float[] vector) {
        double sum = 0;
        for (float value : vector) {
            sum += value * value;
        }
        return Math.sqrt(sum);
    }
}
