package spring.ai.example.spring_ai_demo.rag.retrieval;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * BM25 使用的轻量分词：中文连续文本按相邻两字切成 bigram，英文/数字按词小写。
 *
 * <p>例如“韩立突破筑基” -> 韩立、立突、突破、破筑。bigram 对中文无需词典，
 * 也避免单字切分造成的高噪声；英文查询和代码术语则按空格/标点分词。
 */
public final class RagBm25Tokenizer {

    public List<String> tokenize(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        String normalized = Normalizer.normalize(text, Normalizer.Form.NFKC);
        List<String> tokens = new ArrayList<>();
        List<Integer> hanRun = new ArrayList<>();
        StringBuilder word = new StringBuilder();
        for (int offset = 0; offset < normalized.length(); ) {
            int cp = normalized.codePointAt(offset);
            offset += Character.charCount(cp);
            if (Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN) {
                flushWord(tokens, word);
                hanRun.add(cp);
            } else {
                flushHan(tokens, hanRun);
                if (Character.isLetterOrDigit(cp)) {
                    word.appendCodePoint(Character.toLowerCase(cp));
                } else {
                    flushWord(tokens, word);
                }
            }
        }
        flushHan(tokens, hanRun);
        flushWord(tokens, word);
        return tokens;
    }

    private void flushHan(List<String> tokens, List<Integer> run) {
        if (run.isEmpty()) {
            return;
        }
        if (run.size() == 1) {
            tokens.add(new String(Character.toChars(run.get(0))));
        } else {
            for (int i = 0; i < run.size() - 1; i++) {
                tokens.add(new String(Character.toChars(run.get(i)))
                        + new String(Character.toChars(run.get(i + 1))));
            }
        }
        run.clear();
    }

    private void flushWord(List<String> tokens, StringBuilder word) {
        if (word.length() >= 2) {
            tokens.add(word.toString().toLowerCase(Locale.ROOT));
        }
        word.setLength(0);
    }
}
