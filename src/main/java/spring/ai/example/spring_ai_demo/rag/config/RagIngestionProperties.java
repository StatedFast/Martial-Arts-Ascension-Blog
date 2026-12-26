package spring.ai.example.spring_ai_demo.rag.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "rag.ingest")
@Getter
@Setter
public class RagIngestionProperties {

    /**
     * 只用于把源库本地时间解释为 Instant；不改变源库时钟。
     */
    private String sourceZone = "Asia/Shanghai";

    /**
     * 增量查询回看窗口（分钟）。
     */
    private int incrementalOverlapMinutes = 2;

    private boolean scheduleEnabled = false;
}
