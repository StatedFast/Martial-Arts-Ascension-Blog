package spring.ai.example.spring_ai_demo.rag.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * RAG 问答日志的精简与加密配置。
 *
 * <p>问题、回答、错误信息只保存截断后的密文；完整的长度和检索元数据保留为明文列，方便检索与统计。
 */
@Component
@ConfigurationProperties(prefix = "rag.qa-log")
@Getter
@Setter
public class RagQaLogProperties {

    private boolean enabled = true;

    /**
     * AES-256-GCM 密钥材料。留空时由 jwt.secret 派生一个独立密钥，便于本地零配置启动；
     * 生产环境建议通过 RAG_QA_LOG_KEY 单独注入，并保持稳定，否则旧日志无法解密。
     */
    private String encryptionKey = "";

    /** 问题密文最多保留的字符数。 */
    private int maxQuestionChars = 300;

    /** 回答密文最多保留的字符数（流式回答也按这个上限收集，不保存完整回答）。 */
    private int maxAnswerPreviewChars = 600;

    /** 错误信息密文最多保留的字符数。 */
    private int maxErrorChars = 300;
}
