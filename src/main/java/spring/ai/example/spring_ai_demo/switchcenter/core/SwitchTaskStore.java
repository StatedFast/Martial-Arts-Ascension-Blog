package spring.ai.example.spring_ai_demo.switchcenter.core;

import spring.ai.example.spring_ai_demo.switchcenter.model.SwitchTask;

import java.util.List;
import java.util.Optional;

/**
 * 切换任务的持久化抽象。
 *
 * <p>当前默认实现是内存版（示例/演示够用）；接入真实环境时换成
 * MyBatis-Plus 实现即可（两张表：switch_task / switch_task_step），
 * 任务编排逻辑完全不用动。
 */
public interface SwitchTaskStore {

    void save(SwitchTask task);

    Optional<SwitchTask> find(String taskId);

    /** 按创建时间倒序 */
    List<SwitchTask> listNewestFirst(int limit);
}
