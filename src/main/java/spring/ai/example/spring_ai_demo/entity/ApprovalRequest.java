package spring.ai.example.spring_ai_demo.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 发布审批记录。
 *
 * 这是 HITL 的服务端事实来源：MCP 只能创建 PENDING 审批单和 status=0 的草稿，
 * 只有管理员在这个流程中 approve 后才能 execute；模型没有发布能力。
 */
@Data
@TableName("blog_approval_request")
public class ApprovalRequest {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long applicantId;
    private String applicantUsername;
    private String toolName;

    /** 参数摘要（JSON），不保存模型上下文或提示词。 */
    private String paramsSummary;
    private String paramsHash;

    private Long articleId;

    /** PENDING / APPROVED / REJECTED / EXECUTED / FAILED */
    private String status;

    private Long approverId;
    private String approverUsername;
    private LocalDateTime decidedAt;
    private String decisionComment;

    private String idempotencyKey;
    private LocalDateTime executedAt;
    private String executionResult;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;
}
