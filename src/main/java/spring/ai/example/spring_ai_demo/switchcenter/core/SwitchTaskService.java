package spring.ai.example.spring_ai_demo.switchcenter.core;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import spring.ai.example.spring_ai_demo.exception.BusinessException;
import spring.ai.example.spring_ai_demo.switchcenter.model.SwitchContext;
import spring.ai.example.spring_ai_demo.switchcenter.model.SwitchStep;
import spring.ai.example.spring_ai_demo.switchcenter.model.SwitchStepDefinition;
import spring.ai.example.spring_ai_demo.switchcenter.model.SwitchStepStatus;
import spring.ai.example.spring_ai_demo.switchcenter.model.SwitchTarget;
import spring.ai.example.spring_ai_demo.switchcenter.model.SwitchTask;
import spring.ai.example.spring_ai_demo.switchcenter.model.SwitchTaskStatus;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 切换任务编排器：整个「切换任务流」的引擎。
 *
 * <p>职责边界：
 * <ul>
 *   <li>这里只关心「步骤链怎么跑、状态怎么流转、失败怎么重试」；</li>
 *   <li>「每一步具体做什么」由 {@link SwitchOperator} 实现；</li>
 *   <li>「任务存哪」由 {@link SwitchTaskStore} 实现。</li>
 * </ul>
 * 所以新增任何切换业务都不需要动这个类。
 *
 * <p>并发控制：
 * <ul>
 *   <li>同一对象同时只允许一个任务（runningKeys 去重），避免主备来回切；</li>
 *   <li>任务的 status / steps 只在 {@code synchronized (task)} 内修改与拷贝，
 *       接口读到的永远是自洽快照。</li>
 * </ul>
 */
@Service
@Slf4j
public class SwitchTaskService {

    private static final DateTimeFormatter TASK_ID_FORMAT = DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS");

    private static final String DIRECTION_PRIMARY_TO_STANDBY = "PRIMARY_TO_STANDBY";
    private static final String DIRECTION_STANDBY_TO_PRIMARY = "STANDBY_TO_PRIMARY";

    private final SwitchOperatorRegistry registry;
    private final SwitchTaskStore store;
    private final Executor executor;

    /** bizType:targetId —— 正在执行中的对象 */
    private final Set<String> runningKeys = ConcurrentHashMap.newKeySet();

    public SwitchTaskService(SwitchOperatorRegistry registry,
                             SwitchTaskStore store,
                             @Qualifier("taskExecutor") Executor executor) {
        this.registry = registry;
        this.store = store;
        this.executor = executor;
    }

    // ==================== 对外能力 ====================

    /**
     * 触发一次切换。
     *
     * @param bizType  切换类型
     * @param targetId 对象 id
     * @param operator 触发人（从 JWT 解析出的 username）
     * @return 任务快照（可能已经开始执行）
     */
    public SwitchTask startTask(String bizType, String targetId, String operator) {
        SwitchOperator op = registry.require(bizType);
        SwitchTarget target = op.findTarget(targetId)
                .orElseThrow(() -> new BusinessException(404, "切换对象不存在：" + targetId));

        String runningKey = runningKey(bizType, targetId);
        if (!runningKeys.add(runningKey)) {
            throw new BusinessException(409, "该对象已有切换任务正在执行，请等待结束");
        }

        try {
            SwitchTask task = new SwitchTask();
            task.setId("SW" + LocalDateTime.now().format(TASK_ID_FORMAT)
                    + ThreadLocalRandom.current().nextInt(10, 100));
            task.setBizType(op.bizType());
            task.setBizName(op.bizName());
            task.setTargetId(target.getId());
            task.setTargetName(target.getName());
            String direction = "PRIMARY".equalsIgnoreCase(target.getActiveSide())
                    ? DIRECTION_PRIMARY_TO_STANDBY : DIRECTION_STANDBY_TO_PRIMARY;
            task.setDirection(direction);
            task.setTitle(target.getName() + ("PRIMARY_TO_STANDBY".equals(direction) ? " · 主 → 备" : " · 备 → 主"));
            task.setStatus(SwitchTaskStatus.PENDING);
            task.setOperator(operator);
            task.setCreatedAt(LocalDateTime.now());
            task.setMessage("已提交，等待调度");

            List<SwitchStep> steps = new ArrayList<>();
            for (SwitchStepDefinition definition : op.plan(target, direction)) {
                SwitchStep step = new SwitchStep();
                step.setCode(definition.code());
                step.setName(definition.name());
                step.setDescription(definition.description());
                step.setEstimatedMs(definition.estimatedMs());
                step.setStatus(SwitchStepStatus.PENDING);
                step.setMessage("等待执行");
                steps.add(step);
            }
            if (steps.isEmpty()) {
                throw new BusinessException(500, "切换类型 " + bizType + " 未定义任何步骤");
            }
            task.setSteps(steps);
            store.save(task);

            executor.execute(() -> runTask(task, op, 0));
            log.info("触发切换任务：id={}, bizType={}, target={}, operator={}",
                    task.getId(), bizType, targetId, operator);
            return task.copy();
        } catch (RuntimeException e) {
            runningKeys.remove(runningKey);
            throw e;
        }
    }

    /**
     * 重试失败步骤：只重置这一步，成功后从该步骤继续执行后续步骤。
     */
    public SwitchTask retryStep(String taskId, String stepCode) {
        SwitchTask task = store.find(taskId)
                .orElseThrow(() -> new BusinessException(404, "任务不存在：" + taskId));
        String runningKey = runningKey(task.getBizType(), task.getTargetId());
        if (!runningKeys.add(runningKey)) {
            throw new BusinessException(409, "该对象已有切换任务正在执行，请稍后再试");
        }

        try {
            int index;
            synchronized (task) {
                if (task.getStatus() != SwitchTaskStatus.FAILED) {
                    throw new BusinessException(409, "只有失败的任务才能重试");
                }
                SwitchStep step = task.findStep(stepCode);
                if (step == null) {
                    throw new BusinessException(404, "步骤不存在：" + stepCode);
                }
                if (step.getStatus() != SwitchStepStatus.FAILED) {
                    throw new BusinessException(409, "只有失败的步骤才能重试，当前状态：" + step.getStatus());
                }
                index = task.getSteps().indexOf(step);
                step.setStatus(SwitchStepStatus.PENDING);
                step.setMessage("已提交重试");
                step.setStartedAt(null);
                step.setFinishedAt(null);
                task.setStatus(SwitchTaskStatus.RUNNING);
                task.setFinishedAt(null);
                task.setMessage("重试步骤「" + step.getName() + "」");
            }

            SwitchOperator op = registry.require(task.getBizType());
            int fromIndex = index;
            executor.execute(() -> runTask(task, op, fromIndex));
            log.info("重试切换任务：id={}, step={}", taskId, stepCode);
            return task.copy();
        } catch (RuntimeException e) {
            runningKeys.remove(runningKey);
            throw e;
        }
    }

    public SwitchTask getTask(String taskId) {
        SwitchTask task = store.find(taskId)
                .orElseThrow(() -> new BusinessException(404, "任务不存在：" + taskId));
        return task.copy();
    }

    /** @param bizType 为空表示不过滤 */
    public List<SwitchTask> listTasks(String bizType, int limit) {
        return store.listNewestFirst(limit).stream()
                .filter(task -> bizType == null || bizType.isBlank() || bizType.equals(task.getBizType()))
                .map(SwitchTask::copy)
                .toList();
    }

    public boolean isRunning(String bizType, String targetId) {
        return runningKeys.contains(runningKey(bizType, targetId));
    }

    public int runningCount() {
        return runningKeys.size();
    }

    // ==================== 执行引擎 ====================

    /**
     * 从 fromIndex 开始顺序执行步骤。
     * 任何一步失败 → 任务置 FAILED 并停下，剩余步骤保持 PENDING 等待人工处理。
     */
    private void runTask(SwitchTask task, SwitchOperator op, int fromIndex) {
        String runningKey = runningKey(task.getBizType(), task.getTargetId());
        SwitchTarget target = op.findTarget(task.getTargetId()).orElse(null);

        synchronized (task) {
            task.setStatus(SwitchTaskStatus.RUNNING);
            if (task.getStartedAt() == null) {
                task.setStartedAt(LocalDateTime.now());
            }
            task.setFinishedAt(null);
            task.setMessage("执行中");
        }

        try {
            for (int i = fromIndex; i < task.getSteps().size(); i++) {
                SwitchStep step = task.getSteps().get(i);

                synchronized (task) {
                    step.setStatus(SwitchStepStatus.RUNNING);
                    step.setAttempt(step.getAttempt() + 1);
                    step.setStartedAt(LocalDateTime.now());
                    step.setFinishedAt(null);
                    step.setMessage("执行中…");
                }

                try {
                    op.perform(new SwitchContext(task, target, step));
                    synchronized (task) {
                        step.setStatus(SwitchStepStatus.SUCCESS);
                        step.setFinishedAt(LocalDateTime.now());
                        if (step.getMessage() == null || step.getMessage().isBlank()
                                || "执行中…".equals(step.getMessage())) {
                            step.setMessage("执行成功");
                        }
                    }
                } catch (Exception e) {
                    String reason = e.getMessage() == null || e.getMessage().isBlank()
                            ? e.getClass().getSimpleName() : e.getMessage();
                    synchronized (task) {
                        step.setStatus(SwitchStepStatus.FAILED);
                        step.setFinishedAt(LocalDateTime.now());
                        step.setMessage(reason);
                        task.setStatus(SwitchTaskStatus.FAILED);
                        task.setFinishedAt(LocalDateTime.now());
                        task.setMessage("步骤「" + step.getName() + "」失败：" + reason);
                    }
                    log.warn("切换任务失败：id={}, step={}, reason={}", task.getId(), step.getCode(), reason);
                    if (target != null) {
                        op.afterTaskFinished(target, false);
                    }
                    return;
                }
            }

            synchronized (task) {
                task.setStatus(SwitchTaskStatus.SUCCESS);
                task.setFinishedAt(LocalDateTime.now());
                task.setMessage("切换完成，共 " + task.getSteps().size() + " 个步骤");
            }
            if (target != null) {
                op.afterTaskFinished(target, true);
            }
            log.info("切换任务完成：id={}", task.getId());
        } finally {
            runningKeys.remove(runningKey);
        }
    }

    private String runningKey(String bizType, String targetId) {
        return bizType + ":" + targetId;
    }

    // ==================== 演示数据 ====================

    /**
     * 预置几条历史任务，让「任务栏」一打开就有内容可看（演示用）。
     * 真实环境接入持久化后删掉即可。
     */
    @PostConstruct
    void seedDemoHistory() {
        LocalDateTime yesterday = LocalDateTime.now().minusDays(1).withHour(3).withMinute(12).withSecond(0).withNano(0);
        seed("SW-DEMO-1001", "DR_CLUSTER", "core-pay", yesterday, 3, null);
        seed("SW-DEMO-1002", "DR_CLUSTER", "order-trade", LocalDateTime.now().minusHours(5),
                1, "备集群复制延迟 4.2s，超过 2s 追平阈值");
        seed("SW-DEMO-1003", "DB_REPLICA", "order-db", LocalDateTime.now().minusDays(2),
                3, null);
        seed("SW-DEMO-1004", "DR_CLUSTER", "user-center", LocalDateTime.now().minusMinutes(48),
                3, null);
    }

    private void seed(String id, String bizType, String targetId, LocalDateTime createdAt,
                      int successCount, String failureReason) {
        SwitchOperator op = registry.get(bizType).orElse(null);
        SwitchTarget target = op == null ? null : op.findTarget(targetId).orElse(null);
        if (op == null || target == null || store.find(id).isPresent()) {
            return;
        }
        String direction = DIRECTION_PRIMARY_TO_STANDBY;
        SwitchTask task = new SwitchTask();
        task.setId(id);
        task.setBizType(op.bizType());
        task.setBizName(op.bizName());
        task.setTargetId(target.getId());
        task.setTargetName(target.getName());
        task.setDirection(direction);
        task.setTitle(target.getName() + " · 主 → 备");
        task.setOperator("admin");
        task.setCreatedAt(createdAt);
        task.setStartedAt(createdAt.plusSeconds(5));

        List<SwitchStep> steps = new ArrayList<>();
        List<SwitchStepDefinition> definitions = op.plan(target, direction);
        for (int i = 0; i < definitions.size(); i++) {
            SwitchStepDefinition definition = definitions.get(i);
            SwitchStep step = new SwitchStep();
            step.setCode(definition.code());
            step.setName(definition.name());
            step.setDescription(definition.description());
            step.setEstimatedMs(definition.estimatedMs());
            if (i < successCount) {
                step.setStatus(SwitchStepStatus.SUCCESS);
                step.setAttempt(1);
                step.setStartedAt(createdAt.plusSeconds(20L * (i + 1)));
                step.setFinishedAt(createdAt.plusSeconds(20L * (i + 1) + 12));
                step.setMessage("执行成功");
            } else if (failureReason != null && i == successCount) {
                step.setStatus(SwitchStepStatus.FAILED);
                step.setAttempt(1);
                step.setStartedAt(createdAt.plusSeconds(20L * (i + 1)));
                step.setFinishedAt(createdAt.plusSeconds(20L * (i + 1) + 18));
                step.setMessage(failureReason);
            } else {
                step.setStatus(SwitchStepStatus.PENDING);
                step.setAttempt(0);
                step.setMessage("等待执行");
            }
            steps.add(step);
        }
        task.setSteps(steps);
        task.setFinishedAt(createdAt.plusMinutes(3));
        if (failureReason == null) {
            task.setStatus(SwitchTaskStatus.SUCCESS);
            task.setMessage("切换完成，共 " + steps.size() + " 个步骤");
        } else {
            task.setStatus(SwitchTaskStatus.FAILED);
            task.setMessage("步骤「" + steps.get(successCount).getName() + "」失败：" + failureReason);
        }
        store.save(task);
    }
}
