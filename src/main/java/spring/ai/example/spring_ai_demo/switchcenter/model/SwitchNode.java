package spring.ai.example.spring_ai_demo.switchcenter.model;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 切换对象里的一个节点（主集群 / 备集群、主库 / 从库……）。
 *
 * <p>做成通用结构而不是「集群专用」，是为了让数据库主从、DNS 流量等
 * 其它切换类型也能直接复用同一套前端渲染。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class SwitchNode {

    /** 节点名，如 pay-prod-a */
    private String name;

    /** 可用区 / 机房 */
    private String zone;

    /** HEALTHY / DEGRADED / UNKNOWN */
    private String status;

    /** 版本号或复制位点等附加信息 */
    private String detail;

    public SwitchNode copy() {
        return new SwitchNode(name, zone, status, detail);
    }
}
