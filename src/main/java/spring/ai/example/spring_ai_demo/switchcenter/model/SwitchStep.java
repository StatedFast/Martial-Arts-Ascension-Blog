package spring.ai.example.spring_ai_demo.switchcenter.model;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 任务中的一个步骤实例（带运行时状态）。
 */
@Data
public class SwitchStep {

    /** 步骤模板编码 */
    private String code;

    /** 展示名称 */
    private String name;

    /** 这一步做什么 */
    private String description;

    private SwitchStepStatus status = SwitchStepStatus.PENDING;

    /** 已执行次数（首次执行 = 1，重试后 +1） */
    private int attempt;

    private LocalDateTime startedAt;

    private LocalDateTime finishedAt;

    /** 成功说明或失败原因 */
    private String message;

    /** 预计耗时（毫秒） */
    private long estimatedMs;

    /** 是否允许重试：只有「任务失败 + 本步骤失败」才允许 */
    private boolean retryable;

    public SwitchStep copy() {
        SwitchStep copy = new SwitchStep();
        copy.code = code;
        copy.name = name;
        copy.description = description;
        copy.status = status;
        copy.attempt = attempt;
        copy.startedAt = startedAt;
        copy.finishedAt = finishedAt;
        copy.message = message;
        copy.estimatedMs = estimatedMs;
        copy.retryable = retryable;
        return copy;
    }
}
