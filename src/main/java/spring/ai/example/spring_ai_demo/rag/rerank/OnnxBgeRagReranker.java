package spring.ai.example.spring_ai_demo.rag.rerank;

import ai.djl.huggingface.tokenizers.Encoding;
import ai.djl.huggingface.tokenizers.HuggingFaceTokenizer;
import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import lombok.extern.slf4j.Slf4j;
import spring.ai.example.spring_ai_demo.rag.config.RagRerankProperties;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 本地 BGE cross-encoder reranker（ONNX Runtime）。
 *
 * <p>模型在第一次检索时才加载，避免模型文件缺失/损坏时拖垮应用启动；
 * 模型不存在或初始化失败时 {@link #isAvailable()} 返回 false，上层继续使用 RRF 排序。
 * 查询和文档拼成一个 pair，模型输出 relevance logit，再取 sigmoid 变成 0~1 分数。
 */
@Slf4j
public class OnnxBgeRagReranker implements RagReranker {

    private final RagRerankProperties properties;
    private final Path modelPath;
    private final Path tokenizerPath;
    private final Object initLock = new Object();

    private volatile boolean initialized;
    private volatile boolean available;
    private OrtEnvironment environment;
    private OrtSession session;
    private OrtSession.SessionOptions sessionOptions;
    private HuggingFaceTokenizer tokenizer;
    private Set<String> inputNames = Set.of();

    public OnnxBgeRagReranker(RagRerankProperties properties) {
        this.properties = properties;
        Path directory = Paths.get(properties.getModelPath()).normalize();
        this.modelPath = directory.resolve(properties.getModelFile()).normalize();
        this.tokenizerPath = directory.resolve(properties.getTokenizerFile()).normalize();
    }

    @Override
    public boolean isAvailable() {
        initialize();
        return available;
    }

    @Override
    public String modelId() {
        return available ? "Xenova/bge-reranker-base/onnx/model_quantized.onnx" : "unavailable";
    }

    private void initialize() {
        if (initialized) {
            return;
        }
        synchronized (initLock) {
            if (initialized) {
                return;
            }
            initialized = true;
            if (!Files.isRegularFile(modelPath) || !Files.isRegularFile(tokenizerPath)) {
                log.warn("本地 reranker 模型文件不存在，将回退 RRF: model={}, tokenizer={}",
                        modelPath, tokenizerPath);
                return;
            }
            try {
                this.environment = OrtEnvironment.getEnvironment();
                this.sessionOptions = new OrtSession.SessionOptions();
                if (properties.getIntraOpThreads() > 0) {
                    this.sessionOptions.setIntraOpNumThreads(properties.getIntraOpThreads());
                }
                this.sessionOptions.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
                this.session = environment.createSession(modelPath.toString(), sessionOptions);
                this.inputNames = session.getInputNames();
                int maxLength = Math.max(16, properties.getMaxLength());
                this.tokenizer = HuggingFaceTokenizer.builder()
                        .optTokenizerPath(tokenizerPath)
                        .optTruncation(true)
                        .optTruncateSecondOnly()
                        .optPadding(false)
                        .optMaxLength(maxLength)
                        .build();
                this.available = true;
                log.info("本地 reranker 已就绪: model={}, inputs={}, outputs={}",
                        modelPath, inputNames, session.getOutputNames());
            } catch (Exception e) {
                log.warn("本地 reranker 初始化失败，将回退 RRF: {}", e.getMessage());
                closeResources();
                available = false;
            }
        }
    }

    @Override
    public List<RerankHit> rerank(String query, List<RerankDocument> documents) {
        if (query == null || query.isBlank() || documents == null || documents.isEmpty() || !isAvailable()) {
            return List.of();
        }
        List<RerankHit> hits = new ArrayList<>(documents.size());
        for (RerankDocument document : documents) {
            hits.add(new RerankHit(document.chunkId(), scorePair(query, document)));
        }
        return List.copyOf(hits);
    }

    private double scorePair(String query, RerankDocument document) {
        String documentText = (document.title() == null ? "" : document.title())
                + "\n" + (document.headingPath() == null ? "" : document.headingPath())
                + "\n" + (document.text() == null ? "" : document.text());
        Encoding encoding = tokenizer.encode(query, documentText, true, false);
        long[][] ids = {encoding.getIds()};
        long[][] mask = {encoding.getAttentionMask()};
        long[][] typeIds = {encoding.getTypeIds()};
        Map<String, OnnxTensor> inputs = new HashMap<>();
        try (OnnxTensor idsTensor = OnnxTensor.createTensor(environment, ids);
             OnnxTensor maskTensor = OnnxTensor.createTensor(environment, mask);
             OnnxTensor typeTensor = OnnxTensor.createTensor(environment, typeIds)) {
            for (String inputName : inputNames) {
                switch (inputName) {
                    case "input_ids" -> inputs.put(inputName, idsTensor);
                    case "attention_mask" -> inputs.put(inputName, maskTensor);
                    case "token_type_ids" -> inputs.put(inputName, typeTensor);
                    default -> throw new IllegalStateException("reranker 模型包含未支持的输入: " + inputName);
                }
            }
            try (OrtSession.Result result = session.run(inputs)) {
                Object value = result.get("logits").orElseGet(() -> result.get(0)).getValue();
                double logit;
                if (value instanceof float[][] logits && logits.length > 0 && logits[0].length > 0) {
                    logit = logits[0][0];
                } else if (value instanceof float[] logits && logits.length > 0) {
                    logit = logits[0];
                } else {
                    throw new IllegalStateException("reranker 输出形状不符合预期: "
                            + (value == null ? "null" : value.getClass().getName()));
                }
                return sigmoid(logit);
            }
        } catch (OrtException e) {
            throw new IllegalStateException("reranker ONNX 推理失败: " + e.getMessage(), e);
        }
    }

    private double sigmoid(double logit) {
        if (logit >= 0) {
            double z = Math.exp(-logit);
            return 1.0 / (1.0 + z);
        }
        double z = Math.exp(logit);
        return z / (1.0 + z);
    }

    @Override
    public void close() {
        synchronized (initLock) {
            closeResources();
            available = false;
        }
    }

    private void closeResources() {
        if (tokenizer != null) {
            try {
                tokenizer.close();
            } catch (Exception ignored) {
                // best effort
            }
            tokenizer = null;
        }
        if (session != null) {
            try {
                session.close();
            } catch (Exception ignored) {
                // best effort
            }
            session = null;
        }
        if (sessionOptions != null) {
            try {
                sessionOptions.close();
            } catch (Exception ignored) {
                // best effort
            }
            sessionOptions = null;
        }
    }
}
