package spring.ai.example.spring_ai_demo.switchcenter.model;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 一次切换任务：一个对象 + 一条步骤链 + 一份执行记录。
 */
@Data
public class SwitchTask {

    /** 任务号，对外展示与重试定位都用它 */
    private String id;

    /** 切换类型（DR_CLUSTER / DB_REPLICA …） */
    private String bizType;

    /** 切换类型的展示名 */
    private String bizName;

    /** 被切换对象 id */
    private String targetId;

    /** 被切换对象名 */
    private String targetName;

    /** 任务标题，如「支付核心集群 · 主 → 备」 */
    private String title;

    /** PRIMARY_TO_STANDBY / STANDBY_TO_PRIMARY */
    private String direction;

    private SwitchTaskStatus status = SwitchTaskStatus.PENDING;

    /** 触发人 */
    private String operator;

    private LocalDateTime createdAt;

    private LocalDateTime startedAt;

    private LocalDateTime finishedAt;

    /** 整体结果说明 / 失败原因 */
    private String message;

    private List<SwitchStep> steps = new ArrayList<>();

    public SwitchStep findStep(String code) {
        if (code == null) {
            return null;
        }
        return steps.stream()
                .filter(step -> code.equals(step.getCode()))
                .findFirst()
                .orElse(null);
    }

    /**
     * 深拷贝（含步骤与 retryable 推导）。
     *
     * <p>运行中的任务由后台线程修改，Controller 直接序列化活对象会读到「半截」状态；
     * 统一拷一份快照再返回，接口读到的永远是自洽的一份数据。
     */
    public SwitchTask copy() {
        SwitchTask copy = new SwitchTask();
        copy.id = id;
        copy.bizType = bizType;
        copy.bizName = bizName;
        copy.targetId = targetId;
        copy.targetName = targetName;
        copy.title = title;
        copy.direction = direction;
        copy.status = status;
        copy.operator = operator;
        copy.createdAt = createdAt;
        copy.startedAt = startedAt;
        copy.finishedAt = finishedAt;
        copy.message = message;
        List<SwitchStep> copiedSteps = new ArrayList<>(steps.size());
        for (SwitchStep step : steps) {
            SwitchStep stepCopy = step.copy();
            stepCopy.setRetryable(status == SwitchTaskStatus.FAILED
                    && step.getStatus() == SwitchStepStatus.FAILED);
            copiedSteps.add(stepCopy);
        }
        copy.steps = copiedSteps;
        return copy;
    }
}
