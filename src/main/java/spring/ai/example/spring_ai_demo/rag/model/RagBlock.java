package spring.ai.example.spring_ai_demo.rag.model;

import java.util.List;

/**
 * 清洗后的最小语义单元，而不是一整篇字符串。
 *
 * @param ordinal      清洗后文档内的顺序，从 0 开始
 * @param type         块类型；后续分块器可据此决定是否合并、是否保留代码/表格完整性
 * @param text         清洗后的文本
 * @param headingPath  当前块所处的标题路径（从一级到当前标题）
 * @param headingLevel 仅 HEADING 块有值（1-6），其他块为 0
 */
public record RagBlock(int ordinal, RagBlockType type, String text, List<String> headingPath, int headingLevel) {

    public RagBlock {
        headingPath = headingPath == null ? List.of() : List.copyOf(headingPath);
    }
}
