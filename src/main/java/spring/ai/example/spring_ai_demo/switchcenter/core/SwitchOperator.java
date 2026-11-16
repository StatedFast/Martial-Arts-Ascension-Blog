package spring.ai.example.spring_ai_demo.switchcenter.core;

import spring.ai.example.spring_ai_demo.switchcenter.model.SwitchContext;
import spring.ai.example.spring_ai_demo.switchcenter.model.SwitchStepDefinition;
import spring.ai.example.spring_ai_demo.switchcenter.model.SwitchTarget;

import java.util.List;
import java.util.Optional;

/**
 * 切换业务的扩展点。
 *
 * <p>新增一种「可切换的东西」（数据库主从、DNS 流量、消息集群……）只需要：
 * <ol>
 *   <li>实现本接口并注册为 Spring Bean；</li>
 *   <li>在 {@link #plan} 里定义它的步骤链；</li>
 *   <li>在 {@link #perform} 里执行单个步骤，失败抛异常即可。</li>
 * </ol>
 * 任务编排、状态机、重试、接口、页面渲染都由框架统一处理，不需要改。
 *
 * <p>实现类必须是无状态或线程安全的：同一个 Operator 会被多个任务并发调用。
 */
public interface SwitchOperator {

    /** 类型标识，全局唯一，如 DR_CLUSTER */
    String bizType();

    /** 类型展示名，如「容灾集群」 */
    String bizName();

    /** 列表页的分组说明 */
    default String description() {
        return bizName();
    }

    /** 当前所有可切换对象（返回的是实时对象，框架只读） */
    List<SwitchTarget> listTargets();

    /** 按 id 查找；默认从 listTargets 里找，数据源不同的实现可以覆写 */
    default Optional<SwitchTarget> findTarget(String targetId) {
        return listTargets().stream()
                .filter(target -> target.getId().equals(targetId))
                .findFirst();
    }

    /**
     * 给一次切换生成步骤链。
     *
     * @param target    被切换对象
     * @param direction PRIMARY_TO_STANDBY / STANDBY_TO_PRIMARY
     */
    List<SwitchStepDefinition> plan(SwitchTarget target, String direction);

    /**
     * 执行单个步骤。抛异常 = 这一步失败（框架会把 message 记到步骤上并停下整个任务）。
     */
    void perform(SwitchContext context) throws Exception;

    /**
     * 任务结束回调：切换成功后把「当前活跃侧」翻过去；失败则维持原样。
     * 默认空实现，不需要维护状态的数据源可以不覆写。
     */
    default void afterTaskFinished(SwitchTarget target, boolean success) {
        // no-op
    }
}
