# 容灾切换中心 · 设计与实现说明

> 代码位置：`src/main/java/spring/ai/example/spring_ai_demo/switchcenter/`
> 页面：`/failover`（仅管理员可见）
> 接口前缀：`/api/admin/switch/**`（服务端二次校验 `role = ADMIN`）

## 1. 场景

集群列表页展示每个业务集群的主集群 / 备集群。管理员在某一行的右侧点「切换」，系统生成一条
**切换任务流**：预检 → 数据同步追平 → 流量切换，每一步都有 `执行中 / 成功 / 失败 / 未执行` 状态，
失败步骤可单独重试，成功步骤不允许重试。左侧「任务栏」汇总所有切换任务，点「详细」查看
每个步骤的执行轨迹。

未来还会有其它类型的切换（数据库主从、DNS 流量、消息集群……）。**切换的内容不同，但
「触发 → 生成步骤 → 顺序执行 → 失败停下 → 重试续跑 → 留痕」这套骨架完全一样**，
所以框架和业务必须拆开。

## 2. 分层设计

```
┌─────────────────────────────────────────────────────────────┐
│ 前端 failover.html + failover.js                             │
│ 集群主备卡片 │ 左侧任务栏 │ 步骤时间线 │ 重试（按状态禁用）      │
└───────────────────────────┬─────────────────────────────────┘
                            │ REST（管理员）
┌───────────────────────────▼─────────────────────────────────┐
│ SwitchCenterController       仅做权限校验 + 参数转换           │
└───────────────────────────┬─────────────────────────────────┘
┌───────────────────────────▼─────────────────────────────────┐
│ SwitchTaskService            任务编排引擎（与业务无关）        │
│  · 创建任务 / 生成步骤链     · 顺序执行、失败即停               │
│  · 同对象串行（并发互斥）     · 重试失败步骤并从该步续跑         │
└───────────────┬─────────────────────────────┬───────────────┘
┌───────────────▼──────────────┐  ┌───────────▼───────────────┐
│ SwitchOperatorRegistry       │  │ SwitchTaskStore            │
│ 按 bizType 路由到具体实现      │  │ 任务持久化（默认内存实现）   │
└───────────────┬──────────────┘  └───────────────────────────┘
┌───────────────▼─────────────────────────────────────────────┐
│ SwitchOperator（扩展点）                                       │
│  DrClusterOperator：预检 / 数据追平 / 流量切换                   │
│  DatabaseSwitchOperator：延迟检查 / 摘只读 / 主从互换             │
│  未来：DnsSwitchOperator …（只新增一个 Bean）                   │
└─────────────────────────────────────────────────────────────┘
```

### 为什么这样拆

| 关注点 | 归属 | 新增切换类型是否需要改 |
| --- | --- | --- |
| 「切换谁、有哪几步、每步做什么」 | `SwitchOperator` 实现 | **要改（新增一个类）** |
| 状态机、顺序执行、失败即停、重试续跑 | `SwitchTaskService` | 不用 |
| 任务存储 | `SwitchTaskStore` | 不用（换实现即可） |
| REST 接口 | `SwitchCenterController` | 不用 |
| 页面、任务栏、详情、按钮禁用规则 | `failover.html/js` | 不用 |

## 3. 核心模型

### SwitchTarget（可切换对象）

```text
id, bizType, name, domain, region
activeSide  : PRIMARY | STANDBY      当前承载流量的一侧
status      : HEALTHY | DEGRADED
primary     : { name, zone, status, detail }
standby     : { name, zone, status, detail }
lastSwitchAt, note, switching(查询时回填)
```

### SwitchTask（任务）+ SwitchStep（步骤）

```text
SwitchTask: id, bizType, bizName, targetId, targetName, title, direction,
            status(PENDING/RUNNING/SUCCESS/FAILED), operator,
            createdAt, startedAt, finishedAt, message, steps[]

SwitchStep: code, name, description, status(PENDING/RUNNING/SUCCESS/FAILED),
            attempt, startedAt, finishedAt, message, estimatedMs, retryable
```

`retryable` 不落库，由任务快照统一推导：**任务 FAILED 且该步骤 FAILED** 才为 `true`。
前端只认这个字段，后端重试接口再校验一次。

### 状态机

```text
任务： PENDING ──▶ RUNNING ──▶ SUCCESS
                      │
                      └──▶ FAILED ──(重试失败步骤)──▶ RUNNING ...

步骤： PENDING ──▶ RUNNING ──▶ SUCCESS（终态，不可重试）
                      │
                      └──▶ FAILED（唯一可重试状态）
```

关键规则：

1. **顺序执行**：前一步 SUCCESS 才执行下一步；失败后剩余步骤保持 `PENDING`。
2. **失败即停**：不自动跳过、不自动重试（真实切换宁可停下等人）。
3. **重试是「续跑」不是「重放」**：只重新执行失败的那一步，成功后从下一步继续，
   已成功的步骤不会被重复执行。
4. **同一对象互斥**：`runningKeys` 以 `bizType:targetId` 去重，防止主备被并发来回切。

## 4. 扩展一个新切换类型（3 步）

```java
@Component
@Order(3)                                  // 列表展示顺序
public class DnsSwitchOperator implements SwitchOperator {

    @Override public String bizType()   { return "DNS_GROUP"; }
    @Override public String bizName()   { return "DNS 流量"; }

    @Override public List<SwitchTarget> listTargets() {
        // 返回可切换对象；节点结构复用 SwitchNode
    }

    @Override public List<SwitchStepDefinition> plan(SwitchTarget target, String direction) {
        return List.of(
            new SwitchStepDefinition("precheck", "解析预检", "…", 800),
            new SwitchStepDefinition("ttl",      "TTL 下调",  "…", 600),
            new SwitchStepDefinition("cutover",  "流量切换",  "…", 1500)
        );
    }

    @Override public void perform(SwitchContext ctx) throws Exception {
        // 真正的变更动作；失败直接 throw，message 会落到步骤上
    }

    @Override public void afterTaskFinished(SwitchTarget target, boolean success) {
        // 成功后翻转 activeSide（可选）
    }
}
```

不需要改 Controller、Service、前端。页面顶部类型筛选、任务栏筛选会自动出现新类型。

## 5. 接口

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/admin/switch/types` | 切换类型列表 + 每类对象数 |
| GET | `/api/admin/switch/targets?bizType=` | 可切换对象（含主备、活跃侧、switching） |
| POST | `/api/admin/switch/targets/{targetId}/switch` | 触发切换，body `{ "bizType": "DR_CLUSTER" }` |
| GET | `/api/admin/switch/tasks?bizType=&limit=` | 任务列表 + 执行中数量 |
| GET | `/api/admin/switch/tasks/{taskId}` | 任务详情（步骤快照） |
| POST | `/api/admin/switch/tasks/{taskId}/steps/{stepCode}/retry` | 重试失败步骤 |

统一返回 `Result<T>`；非管理员返回 `code = 403`。

## 6. 前端交互

- **入口**：导航头像下拉 → 「容灾中心」；页面自身也会校验 `isAdmin`，非管理员显示无权限。
- **集群卡片**：主 / 备节点并排展示，带「承载流量」标记；右侧「⇄ 切换」按钮，
  执行中变为「切换中」并禁用；切换前弹出确认框，明确写出切换前后流量走向。
- **任务栏**：屏幕最左侧固定一个「任务栏」竖条，徽标显示执行中任务数；
  点开为抽屉，列出全部任务（可按切换类型筛选），每项显示状态、步骤进度条、时间、触发人。
- **任务详情**：点「详细」打开弹窗，逐步展示状态、说明、结果、耗时与第几次执行；
  执行中的任务每 1.5s 自动刷新，任务结束后停止。
- **重试按钮**：只有失败步骤可点；成功 / 未执行 / 执行中的按钮均为禁用，并附文字说明原因。

## 7. 数据与演示

- `DrClusterOperator` 内置 4 个集群（支付核心、订单交易、用户中心、搜索），
  `DatabaseSwitchOperator` 内置 2 个主从库，用于证明框架可复用。
- 支付核心集群的「数据同步追平」**第一次必定失败**（延迟 4.2s 超过阈值），重试即成功，
  方便现场演示「失败 → 重试 → 续跑」。
- 启动时预置 4 条历史任务（3 条成功、1 条失败），任务栏一打开就有内容。
- 任务存储在内存（`InMemorySwitchTaskStore`），重启即清空，仅用于演示。

## 8. 演进到生产环境

1. **持久化**：实现 `SwitchTaskStore` 的 MyBatis-Plus 版本，建议两张表：

   ```sql
   CREATE TABLE switch_task (
       id VARCHAR(40) PRIMARY KEY,
       biz_type VARCHAR(40) NOT NULL,
       target_id VARCHAR(80) NOT NULL,
       target_name VARCHAR(120),
       title VARCHAR(200),
       direction VARCHAR(40),
       status VARCHAR(20) NOT NULL,
       operator VARCHAR(50),
       message VARCHAR(1000),
       created_at DATETIME, started_at DATETIME, finished_at DATETIME,
       KEY idx_created (created_at), KEY idx_target (biz_type, target_id)
   );

   CREATE TABLE switch_task_step (
       id BIGINT AUTO_INCREMENT PRIMARY KEY,
       task_id VARCHAR(40) NOT NULL,
       step_code VARCHAR(40) NOT NULL,
       step_name VARCHAR(80),
       status VARCHAR(20) NOT NULL,
       attempt INT DEFAULT 0,
       message VARCHAR(1000),
       started_at DATETIME, finished_at DATETIME,
       UNIQUE KEY uk_task_step (task_id, step_code)
   );
   ```

2. **多实例**：`runningKeys` 是 JVM 内互斥，多副本部署需要换成
   Redis 分布式锁（`lock:switch:{bizType}:{targetId}`，带过期时间）或数据库唯一约束。
3. **任务恢复**：进程重启后扫描 RUNNING 任务，按「停在哪个步骤」继续或标记为中断待确认。
4. **审计**：把 `operator`、每一步耗时与结果写入现有 `blog_operation_log` / 独立审计表。
5. **取消 / 超时**：当前只有成功 / 失败两个终态；接入真实管控平台后建议补 `CANCELED`、
   步骤级超时与整体任务超时。
6. **并发安全**：真实 `perform` 必须是幂等的（重试可能重复调用外部接口）。
