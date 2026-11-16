package spring.ai.example.spring_ai_demo.switchcenter.model;

/**
 * 一次切换任务的整体状态。
 *
 * <p>注意：任务失败后仍可重试 —— 重试的是「失败的那个步骤」，
 * 成功后任务会从该步骤继续往下执行，而不是把整个任务重跑一遍。
 */
public enum SwitchTaskStatus {
    /** 已创建，等待线程池调度 */
    PENDING,
    /** 至少有一个步骤在执行 */
    RUNNING,
    /** 全部步骤成功 */
    SUCCESS,
    /** 某一步失败，后续步骤保持 PENDING，等待人工重试或终止 */
    FAILED
}
