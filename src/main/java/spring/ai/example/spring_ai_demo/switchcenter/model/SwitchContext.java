package spring.ai.example.spring_ai_demo.switchcenter.model;

import lombok.Getter;

/**
 * 步骤执行上下文：业务实现从里面拿「切谁、切哪一步、第几次执行」。
 *
 * <p>业务实现只需要做三件事：
 * <ol>
 *   <li>执行真实动作（这里在示例里用 sleep + 固定规则模拟）；</li>
 *   <li>调用 {@link #log(String)} 记录这一步的结果说明；</li>
 *   <li>失败时直接抛异常 —— 框架会捕获并把异常信息落到步骤的失败原因里。</li>
 * </ol>
 */
@Getter
public class SwitchContext {

    private final SwitchTask task;

    private final SwitchTarget target;

    private final SwitchStep step;

    public SwitchContext(SwitchTask task, SwitchTarget target, SwitchStep step) {
        this.task = task;
        this.target = target;
        this.step = step;
    }

    /** 记录步骤结果说明（成功提示 / 中间进度） */
    public void log(String message) {
        step.setMessage(message);
    }

    /** 当前是第几次执行（1 = 首次，>1 = 重试） */
    public int currentAttempt() {
        return step.getAttempt();
    }
}
