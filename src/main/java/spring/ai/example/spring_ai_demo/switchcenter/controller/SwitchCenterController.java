package spring.ai.example.spring_ai_demo.switchcenter.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import spring.ai.example.spring_ai_demo.common.Result;
import spring.ai.example.spring_ai_demo.exception.BusinessException;
import spring.ai.example.spring_ai_demo.switchcenter.core.SwitchOperator;
import spring.ai.example.spring_ai_demo.switchcenter.core.SwitchOperatorRegistry;
import spring.ai.example.spring_ai_demo.switchcenter.core.SwitchTaskService;
import spring.ai.example.spring_ai_demo.switchcenter.model.SwitchTarget;
import spring.ai.example.spring_ai_demo.switchcenter.model.SwitchTask;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 容灾切换中心接口（仅管理员）。
 *
 * <p>所有写操作都在服务端做角色二次校验：前端隐藏入口只是体验，
 * 真正的权限边界在这里。新增切换类型不需要新增接口 —— 页面按 bizType 取数。
 */
@RestController
@RequestMapping("/api/admin/switch")
@RequiredArgsConstructor
public class SwitchCenterController {

    private static final String ADMIN_ROLE = "ADMIN";

    private final SwitchOperatorRegistry registry;
    private final SwitchTaskService taskService;

    /** 切换类型（页面顶部的类型筛选 + 任务栏筛选共用） */
    @GetMapping("/types")
    public Result<?> types(@RequestAttribute(value = "role", required = false) String role) {
        if (!isAdmin(role)) {
            return Result.forbidden("仅管理员可访问容灾切换中心");
        }
        List<Map<String, Object>> types = new ArrayList<>();
        for (SwitchOperator operator : registry.all()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("bizType", operator.bizType());
            item.put("bizName", operator.bizName());
            item.put("description", operator.description());
            item.put("targetCount", operator.listTargets().size());
            types.add(item);
        }
        return Result.success(types);
    }

    /** 可切换对象列表（含主备节点、当前活跃侧、是否正在切换） */
    @GetMapping("/targets")
    public Result<?> targets(@RequestAttribute(value = "role", required = false) String role,
                             @RequestParam(required = false) String bizType) {
        if (!isAdmin(role)) {
            return Result.forbidden("仅管理员可访问容灾切换中心");
        }
        List<SwitchTarget> targets = new ArrayList<>();
        for (SwitchOperator operator : registry.all()) {
            if (bizType != null && !bizType.isBlank() && !bizType.equals(operator.bizType())) {
                continue;
            }
            for (SwitchTarget target : operator.listTargets()) {
                SwitchTarget view = target.copy();
                view.setSwitching(taskService.isRunning(operator.bizType(), target.getId()));
                targets.add(view);
            }
        }
        return Result.success(targets);
    }

    /** 触发一次切换任务 */
    @PostMapping("/targets/{targetId}/switch")
    public Result<?> switchTarget(@RequestAttribute(value = "role", required = false) String role,
                                  @RequestAttribute(value = "username", required = false) String username,
                                  @PathVariable String targetId,
                                  @RequestBody(required = false) Map<String, String> body) {
        if (!isAdmin(role)) {
            return Result.forbidden("仅管理员可执行切换");
        }
        String bizType = body == null ? null : body.get("bizType");
        if (bizType == null || bizType.isBlank()) {
            throw new BusinessException(400, "bizType 不能为空");
        }
        SwitchTask task = taskService.startTask(bizType, targetId, username == null ? "admin" : username);
        return Result.success("切换任务已创建", task);
    }

    /** 任务列表（任务栏 / 详情共用；任务栏拿到的是带步骤的完整快照） */
    @GetMapping("/tasks")
    public Result<?> tasks(@RequestAttribute(value = "role", required = false) String role,
                           @RequestParam(required = false) String bizType,
                           @RequestParam(defaultValue = "50") int limit) {
        if (!isAdmin(role)) {
            return Result.forbidden("仅管理员可访问容灾切换中心");
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("tasks", taskService.listTasks(bizType, limit));
        data.put("runningCount", taskService.runningCount());
        return Result.success(data);
    }

    /** 任务详情 */
    @GetMapping("/tasks/{taskId}")
    public Result<?> taskDetail(@RequestAttribute(value = "role", required = false) String role,
                                @PathVariable String taskId) {
        if (!isAdmin(role)) {
            return Result.forbidden("仅管理员可访问容灾切换中心");
        }
        return Result.success(taskService.getTask(taskId));
    }

    /** 重试失败步骤（服务端校验：只有任务失败且该步骤失败时才允许） */
    @PostMapping("/tasks/{taskId}/steps/{stepCode}/retry")
    public Result<?> retryStep(@RequestAttribute(value = "role", required = false) String role,
                               @PathVariable String taskId,
                               @PathVariable String stepCode) {
        if (!isAdmin(role)) {
            return Result.forbidden("仅管理员可执行重试");
        }
        return Result.success("已提交重试", taskService.retryStep(taskId, stepCode));
    }

    private boolean isAdmin(String role) {
        return role != null && ADMIN_ROLE.equalsIgnoreCase(role.trim());
    }
}
