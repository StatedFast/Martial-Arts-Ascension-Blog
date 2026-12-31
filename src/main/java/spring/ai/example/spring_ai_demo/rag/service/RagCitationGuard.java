package spring.ai.example.spring_ai_demo.rag.service;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 对最终回答做服务端引用校验，而不是只靠提示词“自觉”。
 *
 * <p>规则：有资料时，回答必须带至少一个有效 [n] 编号，且不能出现越界编号；
 * 没有资料时不允许出现任何引用编号。证据不足时允许模型直接回答“无法确定”，
 * 这样不会逼迫模型在没有依据时强行编造带引用的结论。</p>
 */
public final class RagCitationGuard {

    private static final Pattern CITATION = Pattern.compile("\\[(\\d{1,3})\\]");
    private static final String INSUFFICIENT_MARK = "无法确定";

    private RagCitationGuard() {
    }

    public static String enforce(String answer, int evidenceCount) {
        if (answer == null || answer.isBlank()) {
            return "无法确定：当前没有生成有效回答，请稍后重试。";
        }
        int safeCount = Math.max(0, evidenceCount);
        boolean hasCitation = false;
        boolean hasOutOfRange = false;
        Matcher matcher = CITATION.matcher(answer);
        while (matcher.find()) {
            hasCitation = true;
            try {
                int index = Integer.parseInt(matcher.group(1));
                if (index < 1 || index > safeCount) {
                    hasOutOfRange = true;
                }
            } catch (NumberFormatException e) {
                hasOutOfRange = true;
            }
        }
        if (safeCount == 0) {
            if (hasCitation) {
                return "无法确定：当前没有检索到足够的可引用资料。";
            }
            return answer;
        }
        if (hasOutOfRange) {
            return "无法确定：当前回答引用了不存在的资料编号，已拒绝展示。";
        }
        if (hasCitation) {
            return answer;
        }
        // 允许有根据的“无法确定”回答，不强迫模型在证据不足时生成引用。
        return answer.contains(INSUFFICIENT_MARK)
                ? answer
                : "无法确定：当前回答没有提供资料编号引用，请换一种更具体的问题。";
    }
}
