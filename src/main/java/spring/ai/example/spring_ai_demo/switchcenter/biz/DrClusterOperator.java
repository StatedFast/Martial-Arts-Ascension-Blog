package spring.ai.example.spring_ai_demo.switchcenter.biz;

import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import spring.ai.example.spring_ai_demo.switchcenter.core.SwitchOperator;
import spring.ai.example.spring_ai_demo.switchcenter.model.SwitchContext;
import spring.ai.example.spring_ai_demo.switchcenter.model.SwitchNode;
import spring.ai.example.spring_ai_demo.switchcenter.model.SwitchStep;
import spring.ai.example.spring_ai_demo.switchcenter.model.SwitchStepDefinition;
import spring.ai.example.spring_ai_demo.switchcenter.model.SwitchTarget;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 容灾集群切换（示例实现）。
 *
 * <p>三步：预检 → 数据追平 → 流量切换。
 * 为了让「失败 + 重试」这条链路可以现场演示，支付核心集群的
 * 「数据追平」在第一次执行时故意抛错，重试即成功；其余集群一次通过。
 *
 * <p>真实实现里把 {@link #perform} 换成对管控平台 / K8s / DNS 的调用即可，
 * 步骤链、状态机、页面都不需要改。
 */
@Component
@Order(1)
public class DrClusterOperator implements SwitchOperator {

    public static final String BIZ_TYPE = "DR_CLUSTER";

    private static final String STEP_PRECHECK = "precheck";
    private static final String STEP_SYNC = "sync";
    private static final String STEP_TRAFFIC = "traffic";

    private final Map<String, SwitchTarget> targets = new LinkedHashMap<>();

    public DrClusterOperator() {
        LocalDateTime now = LocalDateTime.now();
        add(new SwitchTarget(), "core-pay", "支付核心集群", "支付交易域",
                "华东 · 上海", "PRIMARY", "HEALTHY",
                node("pay-prod-a", "上海 · 可用区 A", "HEALTHY", "v3.8.2"),
                node("pay-prod-b", "上海 · 可用区 B", "HEALTHY", "v3.8.2"),
                now.minusDays(30), "演练对象：首次「数据追平」会故意失败，可现场演示重试");
        add(new SwitchTarget(), "order-trade", "订单交易集群", "交易履约域",
                "华北 · 北京", "PRIMARY", "DEGRADED",
                node("order-prod-a", "北京 · 可用区 A", "HEALTHY", "v2.14.0"),
                node("order-prod-b", "北京 · 可用区 B", "DEGRADED", "v2.14.0"),
                now.minusDays(12), "备集群复制延迟偏高，切换前请确认追平");
        add(new SwitchTarget(), "user-center", "用户中心集群", "账号与权限域",
                "华南 · 深圳", "STANDBY", "HEALTHY",
                node("user-prod-a", "深圳 · 可用区 A", "HEALTHY", "v1.9.6"),
                node("user-prod-b", "深圳 · 可用区 B", "HEALTHY", "v1.9.6"),
                now.minusDays(3), "当前流量在备集群，主集群已修复待回切");
        add(new SwitchTarget(), "search", "搜索服务集群", "内容检索域",
                "华东 · 杭州", "PRIMARY", "HEALTHY",
                node("search-prod-a", "杭州 · 可用区 A", "HEALTHY", "v4.2.1"),
                node("search-prod-b", "杭州 · 可用区 B", "HEALTHY", "v4.2.1"),
                now.minusDays(45), null);
    }

    private void add(SwitchTarget target, String id, String name, String domain, String region,
                     String activeSide, String status, SwitchNode primary, SwitchNode standby,
                     LocalDateTime lastSwitchAt, String note) {
        target.setId(id);
        target.setBizType(BIZ_TYPE);
        target.setName(name);
        target.setDomain(domain);
        target.setRegion(region);
        target.setActiveSide(activeSide);
        target.setStatus(status);
        target.setPrimary(primary);
        target.setStandby(standby);
        target.setLastSwitchAt(lastSwitchAt);
        target.setNote(note);
        targets.put(id, target);
    }

    private SwitchNode node(String name, String zone, String status, String detail) {
        return new SwitchNode(name, zone, status, detail);
    }

    @Override
    public String bizType() {
        return BIZ_TYPE;
    }

    @Override
    public String bizName() {
        return "容灾集群";
    }

    @Override
    public String description() {
        return "跨可用区主备集群切换，适用于机房级故障演练与真实容灾";
    }

    @Override
    public List<SwitchTarget> listTargets() {
        return new ArrayList<>(targets.values());
    }

    @Override
    public List<SwitchStepDefinition> plan(SwitchTarget target, String direction) {
        return List.of(
                new SwitchStepDefinition(STEP_PRECHECK, "切换前预检",
                        "检查主备集群连通性、时钟偏移、版本一致性", 900),
                new SwitchStepDefinition(STEP_SYNC, "数据同步追平",
                        "等待备集群追平主集群增量日志，延迟低于 2s 才允许切换", 1800),
                new SwitchStepDefinition(STEP_TRAFFIC, "流量切换与验证",
                        "网关权重逐步切至目标集群，并做健康检查", 1300)
        );
    }

    @Override
    public void perform(SwitchContext context) throws Exception {
        SwitchStep step = context.getStep();
        SwitchTarget target = context.getTarget();
        String targetSide = "PRIMARY".equalsIgnoreCase(target.getActiveSide())
                ? target.getStandby().getName() : target.getPrimary().getName();

        switch (step.getCode()) {
            case STEP_PRECHECK -> {
                sleep(900);
                context.log("主备连通性、时钟偏移、版本号 3 项检查通过");
            }
            case STEP_SYNC -> {
                sleep(1800);
                // 演练规则：支付核心集群第一次执行必定失败，重试后成功
                if ("core-pay".equals(target.getId()) && context.currentAttempt() == 1) {
                    throw new IllegalStateException("备集群分片 shard-03 延迟 4.2s，超过 2s 追平阈值");
                }
                context.log("增量日志已追平（延迟 0.08s），可以安全切换");
            }
            case STEP_TRAFFIC -> {
                sleep(1300);
                context.log("网关权重已切至 " + targetSide + "，健康检查 3/3 通过");
            }
            default -> throw new IllegalStateException("未知步骤：" + step.getCode());
        }
    }

    @Override
    public void afterTaskFinished(SwitchTarget target, boolean success) {
        if (!success) {
            return;
        }
        target.setActiveSide("PRIMARY".equalsIgnoreCase(target.getActiveSide()) ? "STANDBY" : "PRIMARY");
        target.setStatus("HEALTHY");
        target.setLastSwitchAt(LocalDateTime.now());
    }

    private void sleep(long millis) throws InterruptedException {
        Thread.sleep(millis);
    }
}
