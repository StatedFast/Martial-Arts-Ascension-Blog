package spring.ai.example.spring_ai_demo.rag.model;

import java.util.Locale;

/**
 * RAG 检索的访问范围。
 *
 * <p>userId/role 只能由服务端从 JWT 请求属性或服务端注入的 MCP _meta 中传入，
 * 不接受模型作为工具参数填写。匿名范围只允许 PUBLIC；登录用户还能看到自己的
 * 非公开文章；管理员可检索全部已入库文章。</p>
 */
public record RagAccessScope(Long userId, String role) {

    public RagAccessScope {
        role = role == null ? "" : role.trim().toUpperCase(Locale.ROOT);
    }

    public static RagAccessScope anonymous() {
        return new RagAccessScope(null, "");
    }

    public static RagAccessScope of(Long userId, String role) {
        return new RagAccessScope(userId, role);
    }

    public boolean isAdmin() {
        return "ADMIN".equals(role);
    }
}
