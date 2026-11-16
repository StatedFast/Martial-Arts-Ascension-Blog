package spring.ai.example.spring_ai_demo.switchcenter.model;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 可切换对象（容灾集群、数据库主从、DNS 流量组……）的统一视图。
 *
 * <p>页面左侧列表只认这个结构，所以新增一种切换类型时不需要改前端。
 */
@Data
public class SwitchTarget {

    /** 业务内唯一 id */
    private String id;

    /** 所属切换类型，对应 SwitchOperator#bizType() */
    private String bizType;

    /** 展示名，如「支付核心集群」 */
    private String name;

    /** 业务域 / 用途说明 */
    private String domain;

    /** 地域，如「华东 · 上海」 */
    private String region;

    /** 当前承载流量的那一侧：PRIMARY / STANDBY */
    private String activeSide;

    /** 整体健康度：HEALTHY / DEGRADED / UNKNOWN */
    private String status;

    /** 主节点 */
    private SwitchNode primary;

    /** 备节点 */
    private SwitchNode standby;

    /** 是否有切换任务正在执行（由服务层在查询时回填，不落库） */
    private boolean switching;

    /** 最近一次成功切换时间 */
    private LocalDateTime lastSwitchAt;

    /** 备注：如当前处于降级状态的原因 */
    private String note;

    public SwitchTarget copy() {
        SwitchTarget copy = new SwitchTarget();
        copy.id = id;
        copy.bizType = bizType;
        copy.name = name;
        copy.domain = domain;
        copy.region = region;
        copy.activeSide = activeSide;
        copy.status = status;
        copy.primary = primary == null ? null : primary.copy();
        copy.standby = standby == null ? null : standby.copy();
        copy.switching = switching;
        copy.lastSwitchAt = lastSwitchAt;
        copy.note = note;
        return copy;
    }
}
