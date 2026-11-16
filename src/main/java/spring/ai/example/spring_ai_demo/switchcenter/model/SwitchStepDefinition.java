package spring.ai.example.spring_ai_demo.switchcenter.model;

/**
 * 步骤「模板」：由业务方（{@code SwitchOperator}）在创建任务时给出，
 * 只描述这一步叫什么、大概耗时多久，不含任何运行时状态。
 *
 * @param code        步骤编码，同一模板内唯一，重试接口按它定位步骤
 * @param name        展示名称
 * @param description 这一步做什么（展示在任务详情里，便于值班同学判断影响面）
 * @param estimatedMs 预计耗时，仅用于前端展示进度提示
 */
public record SwitchStepDefinition(
        String code,
        String name,
        String description,
        long estimatedMs
) {
}
