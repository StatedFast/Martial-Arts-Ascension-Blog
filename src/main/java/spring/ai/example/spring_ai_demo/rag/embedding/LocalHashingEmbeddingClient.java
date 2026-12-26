package spring.ai.example.spring_ai_demo.rag.embedding;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 零依赖的本地特征哈希词法向量。
 *
 * <p>它把英文单词、中文单字和中文相邻二字（bigram）哈希到固定维度并做 L2 归一化。
 * 这不是神经网络 embedding，不能理解同义词；但能真实跑通“向量入库 → 余弦检索 → 注入上下文”的链路，
 * 且无需 API Key，适合作为可替换的默认实现。中文同义/跨语言语义检索应切换 provider=openai。
 */
public class LocalHashingEmbeddingClient implements RagEmbeddingClient {

    private static final Pattern ASCII_WORD = Pattern.compile("[a-z0-9_+#.-]+");
    private static final int FNV_OFFSET = 0x811c9dc5;
    private static final int FNV_PRIME = 0x01000193;
    // 单字只作为弱召回信号，避免“的/性/新”等常见单字让无关文章靠余弦相似度混进结果。
    private static final float UNIGRAM_WEIGHT = 0.05f;
    private static final float BIGRAM_WEIGHT = 1.0f;
    private static final float WHOLE_TERM_WEIGHT = 1.5f;

    private final int dimension;

    public LocalHashingEmbeddingClient(int dimension) {
        if (dimension < 16 || dimension > 8192) {
            throw new IllegalArgumentException("rag.embedding.dimension 需在 16-8192 之间");
        }
        this.dimension = dimension;
    }

    @Override
    public String modelId() {
        return "local-hash-v4-" + dimension;
    }

    @Override
    public List<float[]> embed(List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return List.of();
        }
        List<float[]> vectors = new ArrayList<>(texts.size());
        for (String text : texts) {
            vectors.add(embedOne(text));
        }
        return vectors;
    }

    private float[] embedOne(String raw) {
        float[] vector = new float[dimension];
        if (raw == null || raw.isBlank()) {
            return vector;
        }
        String text = Normalizer.normalize(raw, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        Matcher matcher = ASCII_WORD.matcher(text);
        int cursor = 0;
        while (matcher.find()) {
            addCjkTokens(text.substring(cursor, matcher.start()), vector);
            addToken("w:" + matcher.group(), vector, 1.0f);
            cursor = matcher.end();
        }
            addCjkTokens(text.substring(cursor), vector);
        return RagVectors.normalize(vector);
    }

    /**
     * 连续汉字区域：每个字一个 unigram，相邻两个字一个 bigram，并保留 2-4 字的短词整体。
     */
    private void addCjkTokens(String segment, float[] vector) {
        int[] codePoints = segment.codePoints().toArray();
        int start = 0;
        while (start < codePoints.length) {
            while (start < codePoints.length && !isCjk(codePoints[start])) {
                start++;
            }
            int end = start;
            while (end < codePoints.length && isCjk(codePoints[end])) {
                end++;
            }
            if (start < end) {
                addCjkRun(codePoints, start, end, vector);
            }
            start = end;
        }
    }

    private void addCjkRun(int[] codePoints, int start, int end, float[] vector) {
        for (int i = start; i < end; i++) {
            addToken("c:" + new String(codePoints, i, 1), vector, UNIGRAM_WEIGHT);
            if (i + 1 < end) {
                addToken("b:" + new String(codePoints, i, 2), vector, BIGRAM_WEIGHT);
            }
        }
        int length = end - start;
        if (length >= 2 && length <= 4) {
            addToken("t:" + new String(codePoints, start, length), vector, WHOLE_TERM_WEIGHT);
        }
    }

    private boolean isCjk(int codePoint) {
        Character.UnicodeScript script = Character.UnicodeScript.of(codePoint);
        return script == Character.UnicodeScript.HAN;
    }

    private void addToken(String token, float[] vector, float weight) {
        int hash = fnv1a(token.getBytes(StandardCharsets.UTF_8));
        int index = Math.floorMod(hash, dimension);
        // 用哈希的另一位决定符号：不同 token 在低维空间碰撞时不会永远只做正向累加。
        float sign = ((hash >>> 1) & 1) == 0 ? 1.0f : -1.0f;
        vector[index] += sign * weight;
    }

    private int fnv1a(byte[] bytes) {
        int hash = FNV_OFFSET;
        for (byte b : bytes) {
            hash ^= (b & 0xff);
            hash *= FNV_PRIME;
        }
        return hash;
    }
}
