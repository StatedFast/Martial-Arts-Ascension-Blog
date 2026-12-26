package spring.ai.example.spring_ai_demo.rag.model;

/**
 * 管理员调试检索的请求体；topK 可为空，使用 rag.retrieval.top-k。
 */
public record RagSearchRequest(String query, Integer topK) {
}
