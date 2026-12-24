package spring.ai.example.spring_ai_demo.service;

import spring.ai.example.spring_ai_demo.dto.ArticleDTO;
import spring.ai.example.spring_ai_demo.entity.ApprovalRequest;

import java.util.List;

/**
 * 发布审批：草稿提交、管理员决策、审批通过后的幂等执行。
 */
public interface ApprovalService {

    String TOOL_PREPARE_PUBLISH = "preparePublishApproval";

    String STATUS_PENDING = "PENDING";
    String STATUS_APPROVED = "APPROVED";
    String STATUS_REJECTED = "REJECTED";
    String STATUS_EXECUTED = "EXECUTED";
    String STATUS_FAILED = "FAILED";

    String NOT_EXECUTED = "NOT_EXECUTED";

    ApprovalRequest submitPublishApproval(Long applicantId, ArticleDTO articleDTO);

    List<ApprovalRequest> listApprovals(String status);

    ApprovalRequest getApproval(Long id);

    ApprovalRequest approve(Long id, Long approverId, String comment);

    ApprovalRequest reject(Long id, Long approverId, String comment);

    ApprovalRequest execute(Long id, Long executorId, String idempotencyKey);
}
