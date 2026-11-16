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
 * 数据库主从切换（示例实现）—— 用来证明框架的扩展性：
 * 只新增了这一个类，任务栏、详情弹窗、重试、权限全部复用，没有改任何框架代码。
 *
 * <p>步骤：复制延迟检查 → 只读流量摘除 → 主从角色互换。
 */
@Component
@Order(2)
public class DatabaseSwitchOperator implements SwitchOperator {

    public static final String BIZ_TYPE = "DB_REPLICA";

    private final Map<String, SwitchTarget> targets = new LinkedHashMap<>();

    public DatabaseSwitchOperator() {
        add("order-db", "订单主库", "交易履约域", "华东 · 杭州", "PRIMARY",
                node("mysql-order-master", "杭州 · 可用区 A", "HEALTHY", "MySQL 8.4 · 主"),
                node("mysql-order-slave", "杭州 · 可用区 B", "HEALTHY", "MySQL 8.4 · 从"),
                LocalDateTime.now().minusDays(60), null);
        add("user-db", "用户主库", "账号与权限域", "华南 · 深圳", "PRIMARY",
                node("mysql-user-master", "深圳 · 可用区 A", "HEALTHY", "MySQL 8.4 · 主"),
                node("mysql-user-slave", "深圳 · 可用区 B", "HEALTHY", "MySQL 8.4 · 从"),
                LocalDateTime.now().minusDays(90), null);
    }

    private void add(String id, String name, String domain, String region, String activeSide,
                     SwitchNode primary, SwitchNode standby, LocalDateTime lastSwitchAt, String note) {
        SwitchTarget target = new SwitchTarget();
        target.setId(id);
        target.setBizType(BIZ_TYPE);
        target.setName(name);
        target.setDomain(domain);
        target.setRegion(region);
        target.setActiveSide(activeSide);
        target.setStatus("HEALTHY");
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
        return "数据库主从";
    }

    @Override
    public String description() {
        return "MySQL 主从角色互换，含只读流量摘除与复制延迟校验";
    }

    @Override
    public List<SwitchTarget> listTargets() {
        return new ArrayList<>(targets.values());
    }

    @Override
    public List<SwitchStepDefinition> plan(SwitchTarget target, String direction) {
        return List.of(
                new SwitchStepDefinition("repl-lag", "复制延迟检查",
                        "确认从库 Seconds_Behind_Master 低于 1s，且无大事务阻塞", 700),
                new SwitchStepDefinition("readonly", "只读流量摘除",
                        "把只读路由从待下线节点摘除，等待连接池排空", 900),
                new SwitchStepDefinition("promote", "主从角色互换",
                        "提升从库为主库，改写写路由并校验双写一致性", 1100)
        );
    }

    @Override
    public void perform(SwitchContext context) throws Exception {
        SwitchStep step = context.getStep();
        SwitchTarget target = context.getTarget();
        String targetNode = "PRIMARY".equalsIgnoreCase(target.getActiveSide())
                ? target.getStandby().getName() : target.getPrimary().getName();

        switch (step.getCode()) {
            case "repl-lag" -> {
                Thread.sleep(700);
                context.log("Seconds_Behind_Master = 0，无大事务阻塞");
            }
            case "readonly" -> {
                Thread.sleep(900);
                context.log("只读路由已摘除，连接池已排空");
            }
            case "promote" -> {
                Thread.sleep(1100);
                context.log("已提升 " + targetNode + " 为主库，写路由切换完成");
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
        target.setLastSwitchAt(LocalDateTime.now());
    }
}
