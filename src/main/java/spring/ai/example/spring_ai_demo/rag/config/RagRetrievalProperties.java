package spring.ai.example.spring_ai_demo.rag.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "rag.retrieval")
@Getter
@Setter
public class RagRetrievalProperties {

    /** vector、lexical 或 hybrid。默认双路召回 + RRF。 */
    private String mode = "hybrid";

    /** RRF 平滑常数，通常 60；越大越弱化头部名次差距。 */
    private int rrfK = 60;

    /** hybrid 模式中向量通道的 RRF 权重。 */
    private double vectorWeight = 1.0;

    /** hybrid 模式中 BM25 通道的 RRF 权重。 */
    private double lexicalWeight = 1.0;

    /** 默认送入模型的片段数。 */
    private int topK = 5;

    /** 余弦相似度下限；低于该值的片段不进 prompt。 */
    private double minScore = 0.08;

    /** 每篇文章最多几个片段，避免一个长章节占满全部上下文。 */
    private int maxPerDocument = 2;

    /** 管理员调试检索的 topK 上限。 */
    private int maxTopK = 10;

    /** 向 pgvector 取候选时，按 topK 放大的倍数；候选越多，阈值/每篇限流后越不容易缺结果。 */
    private int candidateMultiplier = 4;

    /** 向 pgvector 取候选的最小数量，避免 topK 很小时候选池过窄。 */
    private int minCandidateLimit = 20;

    /** 送入模型的检索资料最大字符数，防止长片段把 prompt 撑得过大。 */
    private int maxContextChars = 6000;
}
