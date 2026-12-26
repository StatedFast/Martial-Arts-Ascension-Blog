package spring.ai.example.spring_ai_demo.rag.embedding;

import java.util.List;

/**
 * 把文本变成向量。modelId 也是数据库 rag_chunk_embedding.model 的取值；
 * 换模型后旧向量不会混入新模型的检索结果，下一次全量采集会为缺失向量补建。
 */
public interface RagEmbeddingClient {

    String modelId();

    /**
     * @return 与 texts 一一对应的向量；零文本返回空列表。
     */
    List<float[]> embed(List<String> texts);
}
