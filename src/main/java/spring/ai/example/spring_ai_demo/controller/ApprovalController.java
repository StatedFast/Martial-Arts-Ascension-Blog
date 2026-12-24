package spring.ai.example.spring_ai_demo.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import spring.ai.example.spring_ai_demo.common.Result;
import spring.ai.example.spring_ai_demo.dto.ApprovalDecisionDTO;
import spring.ai.example.spring_ai_demo.entity.Article;
import spring.ai.example.spring_ai_demo.entity.ApprovalRequest;
import spring.ai.example.spring_ai_demo.service.ArticleService;
import spring.ai.example.spring_ai_demo.service.ApprovalService;

/**
 * 管理员发布审批 API。高风险动作不暴露给机器人；只有管理员登录会话能审批/执行。
 */
@RestController
@RequestMapping("/api/admin/approvals")
@RequiredArgsConstructor
public class ApprovalController {

    private final ApprovalService approvalService;
    private final ArticleService articleService;

    @GetMapping
    public Result<?> list(@RequestAttribute(value = "role", required = false) String role,
                          @RequestParam(required = false) String status) {
        if (!isAdmin(role)) {
            return Result.forbidden("仅管理员可查看发布审批");
        }
        return Result.success(approvalService.listApprovals(status));
    }

    @GetMapping("/{id}")
    public Result<?> detail(@RequestAttribute(value = "role", required = false) String role,
                            @PathVariable Long id) {
        if (!isAdmin(role)) {
            return Result.forbidden("仅管理员可查看发布审批");
        }
        return Result.success(approvalService.getApproval(id));
    }

    /**
     * 管理员审批前查看待发布草稿正文。审批列表里的参数摘要不足以支持人工判断，
     * 因此单独提供只读预览，且同样在服务端校验 ADMIN 角色。
     */
    @GetMapping("/{id}/draft")
    public Result<?> draft(@RequestAttribute(value = "role", required = false) String role,
                           @PathVariable Long id) {
        if (!isAdmin(role)) {
            return Result.forbidden("仅管理员可查看待发布草稿");
        }
        ApprovalRequest request = approvalService.getApproval(id);
        Article article = articleService.getById(request.getArticleId());
        if (article == null) {
            return Result.error(404, "审批对应的草稿不存在");
        }
        return Result.success(article);
    }

    @PostMapping("/{id}/approve")
    public Result<?> approve(@RequestAttribute(value = "role", required = false) String role,
                             @RequestAttribute("userId") Long userId,
                             @PathVariable Long id,
                             @RequestBody(required = false) ApprovalDecisionDTO decision) {
        if (!isAdmin(role)) {
            return Result.forbidden("仅管理员可审批发布");
        }
        String comment = decision == null ? null : decision.getComment();
        return Result.success(approvalService.approve(id, userId, comment));
    }

    @PostMapping("/{id}/reject")
    public Result<?> reject(@RequestAttribute(value = "role", required = false) String role,
                            @RequestAttribute("userId") Long userId,
                            @PathVariable Long id,
                            @RequestBody(required = false) ApprovalDecisionDTO decision) {
        if (!isAdmin(role)) {
            return Result.forbidden("仅管理员可审批发布");
        }
        String comment = decision == null ? null : decision.getComment();
        return Result.success(approvalService.reject(id, userId, comment));
    }

    @PostMapping("/{id}/execute")
    public Result<?> execute(@RequestAttribute(value = "role", required = false) String role,
                             @RequestAttribute("userId") Long userId,
                             @PathVariable Long id,
                             @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        if (!isAdmin(role)) {
            return Result.forbidden("仅管理员可执行发布审批");
        }
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return Result.error(400, "Idempotency-Key 不能为空");
        }
        ApprovalRequest request = approvalService.execute(id, userId, idempotencyKey);
        if (ApprovalService.STATUS_FAILED.equals(request.getStatus())) {
            return Result.error(409, request.getExecutionResult());
        }
        return Result.success(request);
    }

    private boolean isAdmin(String role) {
        return role != null && "ADMIN".equalsIgnoreCase(role.trim());
    }
}
