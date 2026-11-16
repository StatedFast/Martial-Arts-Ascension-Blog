package spring.ai.example.spring_ai_demo.switchcenter.model;

/**
 * 单个切换步骤的状态机。
 *
 * <pre>
 * PENDING ──▶ RUNNING ──▶ SUCCESS
 *                │
 *                └──▶ FAILED ──(人工重试)──▶ PENDING ──▶ RUNNING ...
 * </pre>
 *
 * 约束：只有 FAILED 可以重试；SUCCESS 不允许重试（避免重复执行已生效的变更），
 * PENDING 也不允许（它会在前序步骤成功后自动执行）。
 */
public enum SwitchStepStatus {
    /** 尚未执行（包括失败步骤之后的步骤） */
    PENDING,
    /** 正在执行 */
    RUNNING,
    /** 执行成功（终态，不可重试） */
    SUCCESS,
    /** 执行失败（唯一可重试的状态） */
    FAILED
}
