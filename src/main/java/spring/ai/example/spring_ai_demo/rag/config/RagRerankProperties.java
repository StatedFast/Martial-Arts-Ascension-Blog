package spring.ai.example.spring_ai_demo.rag.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 重排配置。默认使用本地 BGE ONNX，不依赖外部服务；模型缺失时自动回退 RRF。
 */
@Component
@ConfigurationProperties(prefix = "rag.rerank")
@Getter
@Setter
public class RagRerankProperties {

    /** 是否尝试启用重排。即使启用，模型缺失或推理失败也会回退。 */
    private boolean enabled = true;

    /** local-onnx 或 none。 */
    private String provider = "local-onnx";

    /** 模型目录，支持绝对路径或相对工作目录的路径。 */
    private String modelPath = "models/bge-reranker-base";

    /** 模型目录下的 ONNX 文件。 */
    private String modelFile = "onnx/model_quantized.onnx";

    /** 模型目录下的分词文件。 */
    private String tokenizerFile = "tokenizer.json";

    /** RRF 融合后送入 reranker 的候选数；最终仍只返回 topK。 */
    private int maxCandidates = 12;

    /** 查询+文档的最大 token 数。 */
    private int maxLength = 512;

    /** ONNX Runtime 的 intra-op 线程数；<=0 时交给运行时自动选择。 */
    private int intraOpThreads = 4;
}
