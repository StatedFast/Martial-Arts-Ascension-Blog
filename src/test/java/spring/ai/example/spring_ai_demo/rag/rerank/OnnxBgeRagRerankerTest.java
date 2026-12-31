package spring.ai.example.spring_ai_demo.rag.rerank;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import spring.ai.example.spring_ai_demo.rag.config.RagRerankProperties;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class OnnxBgeRagRerankerTest {

    @Test
    void missingModelShouldBeUnavailableAndReturnEmpty() {
        RagRerankProperties properties = new RagRerankProperties();
        properties.setModelPath("models/does-not-exist-for-test");
        try (OnnxBgeRagReranker reranker = new OnnxBgeRagReranker(properties)) {
            assertThat(reranker.isAvailable()).isFalse();
            assertThat(reranker.modelId()).isEqualTo("unavailable");
            assertThat(reranker.rerank("问题", List.of(
                    new RagReranker.RerankDocument(1, "标题", "", "正文")))).isEmpty();
        }
    }

    @Test
    void shouldScoreRelevantChineseDocumentHigher() {
        RagRerankProperties properties = new RagRerankProperties();
        properties.setModelPath("models/bge-reranker-base");
        properties.setIntraOpThreads(2);
        Path model = Paths.get(properties.getModelPath(), properties.getModelFile());
        Assumptions.assumeTrue(Files.isRegularFile(model), "本地 BGE 模型未下载，跳过真实 ONNX 推理验证");

        try (OnnxBgeRagReranker reranker = new OnnxBgeRagReranker(properties)) {
            assertThat(reranker.isAvailable()).isTrue();
            List<RagReranker.RerankHit> hits = reranker.rerank("Spring AI 怎么做 RAG 向量检索？", List.of(
                    new RagReranker.RerankDocument(1, "Spring AI RAG 向量检索",
                            "向量召回", "Spring AI 使用 pgvector 做向量相似度召回，再用 RRF 融合和 BGE 重排。"),
                    new RagReranker.RerankDocument(2, "红烧肉做法",
                            "家常菜", "五花肉焯水后炒糖色，加酱油和香料小火慢炖。")
            ));

            assertThat(hits).hasSize(2);
            assertThat(hits).allSatisfy(hit -> assertThat(hit.score()).isBetween(0.0, 1.0));
            double relevant = hits.stream().filter(hit -> hit.chunkId() == 1).findFirst().orElseThrow().score();
            double irrelevant = hits.stream().filter(hit -> hit.chunkId() == 2).findFirst().orElseThrow().score();
            assertThat(relevant).isGreaterThan(irrelevant);
        }
    }
}
