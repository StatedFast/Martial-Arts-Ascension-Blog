package spring.ai.example.spring_ai_demo.rag.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 分块参数。目标长度是首选值，max-size 是硬上限；短章节可以小于 target-size。
 */
@Component
@ConfigurationProperties(prefix = "rag.chunk")
@Getter
@Setter
public class RagChunkingProperties {

    /** 单个 chunk 的最大字符数。 */
    private int maxSize = 800;

    /** 达到该长度后，在下一个语义单元前切块。 */
    private int targetSize = 600;

    /** 相邻 chunk 之间重叠的字符数上限。 */
    private int overlap = 80;

    /** 过短不代表错误；该值只用于文档与参数说明。 */
    private int minSize = 300;
}
