package spring.ai.example.spring_ai_demo.rag.embedding;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import spring.ai.example.spring_ai_demo.rag.config.RagEmbeddingProperties;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 调用任何 OpenAI 兼容的 /embeddings 接口。只依赖 JDK HttpClient 与 Jackson，
 * 不引入新的 Maven 依赖。
 */
public class OpenAiCompatibleEmbeddingClient implements RagEmbeddingClient {

    private final RagEmbeddingProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final String baseUrl;

    public OpenAiCompatibleEmbeddingClient(RagEmbeddingProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        if (properties.getApiKey() == null || properties.getApiKey().isBlank()) {
            throw new IllegalStateException(
                    "rag.embedding.provider=openai 时必须设置环境变量 RAG_EMBEDDING_API_KEY");
        }
        if (properties.getModel() == null || properties.getModel().isBlank()) {
            throw new IllegalStateException("rag.embedding.model 不能为空");
        }
        this.baseUrl = properties.getBaseUrl() == null ? "" : properties.getBaseUrl().replaceAll("/+$", "");
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(Math.max(1, properties.getTimeoutSeconds())))
                .build();
    }

    @Override
    public String modelId() {
        return properties.getModel().trim();
    }

    @Override
    public List<float[]> embed(List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return List.of();
        }
        int batchSize = Math.max(1, Math.min(256, properties.getBatchSize()));
        List<float[]> vectors = new ArrayList<>(texts.size());
        for (int from = 0; from < texts.size(); from += batchSize) {
            vectors.addAll(embedBatch(texts.subList(from, Math.min(from + batchSize, texts.size()))));
        }
        return vectors;
    }

    private List<float[]> embedBatch(List<String> batch) {
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("model", modelId());
            body.put("input", batch);
            String payload = objectMapper.writeValueAsString(body);
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/embeddings"))
                    .timeout(Duration.ofSeconds(Math.max(1, properties.getTimeoutSeconds())))
                    .header("Authorization", "Bearer " + properties.getApiKey().trim())
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new IllegalStateException("embedding 接口返回 HTTP " + response.statusCode()
                        + ": " + abbreviate(response.body()));
            }
            JsonNode data = objectMapper.readTree(response.body()).path("data");
            if (!data.isArray() || data.size() != batch.size()) {
                throw new IllegalStateException("embedding 返回数量不匹配：期望 " + batch.size()
                        + "，实际 " + (data.isArray() ? data.size() : 0));
            }
            List<float[]> ordered = new ArrayList<>(batch.size());
            for (int i = 0; i < batch.size(); i++) {
                ordered.add(null);
            }
            for (int i = 0; i < data.size(); i++) {
                JsonNode item = data.get(i);
                JsonNode embedding = item.path("embedding");
                if (!embedding.isArray() || embedding.isEmpty()) {
                    throw new IllegalStateException("embedding 响应缺少 embedding 数组");
                }
                float[] vector = new float[embedding.size()];
                for (int j = 0; j < embedding.size(); j++) {
                    vector[j] = (float) embedding.get(j).asDouble();
                }
                int index = item.has("index") ? item.get("index").asInt(i) : i;
                if (index < 0 || index >= batch.size() || ordered.get(index) != null) {
                    throw new IllegalStateException("embedding 响应的 index 非法或重复: " + index);
                }
                ordered.set(index, vector);
            }
            return ordered;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("embedding 请求被中断", e);
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("embedding 请求失败: " + e.getMessage(), e);
        }
    }

    private String abbreviate(String value) {
        if (value == null) {
            return "";
        }
        return value.length() <= 400 ? value : value.substring(0, 400) + "...";
    }
}
