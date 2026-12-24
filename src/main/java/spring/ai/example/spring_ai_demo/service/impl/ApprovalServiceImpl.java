package spring.ai.example.spring_ai_demo.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import spring.ai.example.spring_ai_demo.dto.ArticleDTO;
import spring.ai.example.spring_ai_demo.entity.ApprovalRequest;
import spring.ai.example.spring_ai_demo.entity.Article;
import spring.ai.example.spring_ai_demo.entity.User;
import spring.ai.example.spring_ai_demo.exception.BusinessException;
import spring.ai.example.spring_ai_demo.mapper.ApprovalRequestMapper;
import spring.ai.example.spring_ai_demo.mapper.ArticleMapper;
import spring.ai.example.spring_ai_demo.service.ApprovalService;
import spring.ai.example.spring_ai_demo.service.ArticleService;
import spring.ai.example.spring_ai_demo.service.UserService;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Slf4j
@Service
public class ApprovalServiceImpl extends ServiceImpl<ApprovalRequestMapper, ApprovalRequest>
        implements ApprovalService {

    private static final String ADMIN_ROLE = "ADMIN";
    private static final int MAX_CONTENT_LENGTH = 200_000;

    private final ArticleMapper articleMapper;
    private final ArticleService articleService;
    private final UserService userService;
    private final ObjectMapper objectMapper;

    public ApprovalServiceImpl(ArticleMapper articleMapper,
                               ArticleService articleService,
                               UserService userService,
                               ObjectMapper objectMapper) {
        this.articleMapper = articleMapper;
        this.articleService = articleService;
        this.userService = userService;
        this.objectMapper = objectMapper;
    }

    @Override
    @Transactional
    public ApprovalRequest submitPublishApproval(Long applicantId, ArticleDTO articleDTO) {
        if (applicantId == null) {
            throw new BusinessException(401, "缺少申请人身份，无法提交审批");
        }
        User applicant = requireUser(applicantId);
        if (articleDTO == null) {
            throw new BusinessException(400, "文章内容不能为空");
        }

        validateAndNormalize(articleDTO);
        articleDTO.setId(null);
        // 这是高风险工具的唯一落库入口：无论调用方传了什么，都只能是草稿。
        articleDTO.setStatus(0);
        Article draft = articleService.publish(applicantId, articleDTO);
        if (draft == null || draft.getId() == null) {
            throw new BusinessException(500, "创建待发布草稿失败");
        }

        String paramsHash = calculateParamsHash(draft);

        ApprovalRequest request = new ApprovalRequest();
        request.setApplicantId(applicantId);
        request.setApplicantUsername(applicant.getUsername());
        request.setToolName(TOOL_PREPARE_PUBLISH);
        request.setArticleId(draft.getId());
        request.setParamsHash(paramsHash);
        request.setParamsSummary(buildParamsSummary(draft, paramsHash));
        request.setStatus(STATUS_PENDING);
        request.setExecutionResult(NOT_EXECUTED);
        if (!save(request)) {
            throw new BusinessException(500, "创建审批单失败");
        }
        return request;
    }

    @Override
    @Transactional(readOnly = true)
    public List<ApprovalRequest> listApprovals(String status) {
        LambdaQueryWrapper<ApprovalRequest> query = new LambdaQueryWrapper<>();
        if (status != null && !status.isBlank()) {
            query.eq(ApprovalRequest::getStatus, status.trim().toUpperCase());
        }
        query.orderByDesc(ApprovalRequest::getCreateTime).orderByDesc(ApprovalRequest::getId);
        return list(query);
    }

    @Override
    @Transactional(readOnly = true)
    public ApprovalRequest getApproval(Long id) {
        ApprovalRequest request = getById(id);
        if (request == null) {
            throw new BusinessException(404, "审批单不存在");
        }
        return request;
    }

    @Override
    @Transactional
    public ApprovalRequest approve(Long id, Long approverId, String comment) {
        ApprovalRequest request = requirePendingForDecision(id);
        User approver = requireAdmin(approverId);
        request.setStatus(STATUS_APPROVED);
        request.setApproverId(approver.getId());
        request.setApproverUsername(approver.getUsername());
        request.setDecidedAt(LocalDateTime.now());
        request.setDecisionComment(normalizeComment(comment));
        updateById(request);
        return getById(id);
    }

    @Override
    @Transactional
    public ApprovalRequest reject(Long id, Long approverId, String comment) {
        ApprovalRequest request = requirePendingForDecision(id);
        User approver = requireAdmin(approverId);
        request.setStatus(STATUS_REJECTED);
        request.setApproverId(approver.getId());
        request.setApproverUsername(approver.getUsername());
        request.setDecidedAt(LocalDateTime.now());
        request.setDecisionComment(normalizeComment(comment));
        request.setExecutionResult(NOT_EXECUTED);
        updateById(request);
        return getById(id);
    }

    @Override
    @Transactional
    public ApprovalRequest execute(Long id, Long executorId, String idempotencyKey) {
        User executor = requireAdmin(executorId);
        if (executor == null) {
            throw new BusinessException(403, "仅管理员可执行发布审批");
        }
        String key = normalizeIdempotencyKey(idempotencyKey);

        ApprovalRequest request = baseMapper.selectByIdForUpdate(id);
        if (request == null) {
            throw new BusinessException(404, "审批单不存在");
        }
        if (STATUS_EXECUTED.equals(request.getStatus())) {
            if (key.equals(request.getIdempotencyKey())) {
                return request;
            }
            throw new BusinessException(409, "审批单已执行，幂等键不匹配");
        }
        if (STATUS_FAILED.equals(request.getStatus())) {
            if (key.equals(request.getIdempotencyKey())) {
                return request;
            }
            throw new BusinessException(409, "审批单已执行失败，幂等键不匹配");
        }
        if (!STATUS_APPROVED.equals(request.getStatus())) {
            throw new BusinessException(409, "审批未通过，不能执行发布");
        }

        long used = count(new LambdaQueryWrapper<ApprovalRequest>()
                .eq(ApprovalRequest::getIdempotencyKey, key)
                .ne(ApprovalRequest::getId, id));
        if (used > 0) {
            throw new BusinessException(409, "该幂等键已被其他审批单使用");
        }

        Article article = articleMapper.selectByIdForUpdate(request.getArticleId());
        if (article == null) {
            return markExecutionFailed(request, key, "FAILED: 关联文章不存在，未发布");
        }
        if (!request.getApplicantId().equals(article.getAuthorId())) {
            return markExecutionFailed(request, key, "FAILED: 关联文章作者与申请人不一致，未发布");
        }
        if (article.getStatus() == null || article.getStatus() != 0) {
            return markExecutionFailed(request, key, "FAILED: 目标文章已不是待发布草稿，未发布");
        }
        String currentHash = calculateParamsHash(article);
        if (!currentHash.equals(request.getParamsHash())) {
            return markExecutionFailed(request, key, "FAILED: 审批后草稿内容已变化，审批失效，未发布");
        }

        int updated = articleMapper.publishApprovedDraft(article.getId(), request.getApplicantId());
        if (updated != 1) {
            return markExecutionFailed(request, key, "FAILED: 草稿状态更新失败，未发布");
        }

        request.setStatus(STATUS_EXECUTED);
        request.setIdempotencyKey(key);
        request.setExecutedAt(LocalDateTime.now());
        request.setExecutionResult("PUBLISHED: articleId=" + article.getId()
                + ", paramsHash=" + currentHash);
        updateById(request);

        final Long articleId = article.getId();
        invalidateArticleCacheAfterCommit(articleId);
        return request;
    }

    private ApprovalRequest requirePendingForDecision(Long id) {
        ApprovalRequest request = baseMapper.selectByIdForUpdate(id);
        if (request == null) {
            throw new BusinessException(404, "审批单不存在");
        }
        if (!STATUS_PENDING.equals(request.getStatus())) {
            throw new BusinessException(409, "审批单当前状态为 " + request.getStatus() + "，不能再决策");
        }
        return request;
    }

    private User requireUser(Long userId) {
        User user = userService.getUserById(userId);
        if (user == null) {
            throw new BusinessException(401, "用户不存在");
        }
        return user;
    }

    private User requireAdmin(Long userId) {
        if (userId == null) {
            throw new BusinessException(401, "缺少操作者身份");
        }
        User user = requireUser(userId);
        if (!ADMIN_ROLE.equalsIgnoreCase(user.getRole() == null ? "" : user.getRole().trim())) {
            throw new BusinessException(403, "仅管理员可审批或执行发布");
        }
        return user;
    }

    private ApprovalRequest markExecutionFailed(ApprovalRequest request, String key, String message) {
        request.setStatus(STATUS_FAILED);
        request.setIdempotencyKey(key);
        request.setExecutedAt(LocalDateTime.now());
        request.setExecutionResult(message);
        updateById(request);
        return request;
    }

    private void validateAndNormalize(ArticleDTO dto) {
        if (dto.getTitle() == null || dto.getTitle().isBlank()) {
            throw new BusinessException(400, "文章标题不能为空");
        }
        dto.setTitle(dto.getTitle().trim());
        if (dto.getTitle().length() > 200) {
            throw new BusinessException(400, "文章标题最多 200 个字符");
        }
        if (dto.getContent() == null || dto.getContent().isBlank()) {
            throw new BusinessException(400, "文章正文不能为空");
        }
        if (dto.getContent().length() > MAX_CONTENT_LENGTH) {
            throw new BusinessException(400, "文章正文最多 " + MAX_CONTENT_LENGTH + " 个字符");
        }

        dto.setSummary(normalizeOptional(dto.getSummary()));
        if (dto.getSummary() != null && dto.getSummary().length() > 500) {
            throw new BusinessException(400, "文章摘要最多 500 个字符");
        }
        dto.setCategory(normalizeOptional(dto.getCategory()));
        if (dto.getCategory() != null && dto.getCategory().length() > 50) {
            throw new BusinessException(400, "文章分类最多 50 个字符");
        }
        dto.setTags(normalizeOptional(dto.getTags()));
        if (dto.getTags() != null && dto.getTags().length() > 200) {
            throw new BusinessException(400, "文章标签最多 200 个字符");
        }
        dto.setCoverImage(normalizeOptional(dto.getCoverImage()));
        if (dto.getCoverImage() != null && dto.getCoverImage().length() > 255) {
            throw new BusinessException(400, "封面图片地址最多 255 个字符");
        }
    }

    private String normalizeOptional(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private String normalizeComment(String comment) {
        String value = normalizeOptional(comment);
        if (value != null && value.length() > 500) {
            throw new BusinessException(400, "审批意见最多 500 个字符");
        }
        return value;
    }

    private String normalizeIdempotencyKey(String key) {
        if (key == null || key.isBlank()) {
            throw new BusinessException(400, "Idempotency-Key 不能为空");
        }
        String value = key.trim();
        if (value.length() > 128) {
            throw new BusinessException(400, "Idempotency-Key 最多 128 个字符");
        }
        return value;
    }

    /**
     * 对审批时看到的文章内容做 SHA-256。用长度前缀避免字段拼接产生歧义。
     * 执行时当前草稿只要有一个字段变化，审批就不能自动生效。
     */
    private String calculateParamsHash(Article article) {
        StringBuilder payload = new StringBuilder();
        payload.append(lengthPrefixed(article.getTitle()));
        payload.append(lengthPrefixed(article.getContent()));
        payload.append(lengthPrefixed(article.getSummary()));
        payload.append(lengthPrefixed(article.getCoverImage()));
        payload.append(lengthPrefixed(article.getCategory()));
        payload.append(lengthPrefixed(article.getTags()));
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(payload.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("无法计算发布参数摘要", e);
        }
    }

    private String lengthPrefixed(String value) {
        if (value == null) {
            return "-1:|";
        }
        return value.length() + ":" + value + "|";
    }

    private String buildParamsSummary(Article article, String hash) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("articleId", article.getId());
        summary.put("title", clip(article.getTitle(), 120));
        summary.put("contentLength", article.getContent() == null ? 0 : article.getContent().length());
        summary.put("contentSha256", hash);
        summary.put("category", clip(article.getCategory(), 50));
        summary.put("tags", clip(article.getTags(), 200));
        summary.put("summary", clip(article.getSummary(), 120));
        try {
            return objectMapper.writeValueAsString(summary);
        } catch (Exception e) {
            throw new BusinessException(500, "生成审批参数摘要失败");
        }
    }

    private String clip(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }

    private void invalidateArticleCacheAfterCommit(Long articleId) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    try {
                        articleService.invalidateCache(articleId);
                    } catch (Exception e) {
                        log.warn("发布审批执行成功，但清理文章缓存失败: articleId={}", articleId, e);
                    }
                }
            });
        } else {
            articleService.invalidateCache(articleId);
        }
    }
}
