package spring.ai.example.spring_ai_demo.rag.embedding;

/**
 * 向量小工具。向量不依赖任何第三方数学库，便于直接阅读和单测。
 */
public final class RagVectors {

    private RagVectors() {
    }

    public static float[] normalize(float[] vector) {
        double sum = 0;
        for (float value : vector) {
            sum += value * value;
        }
        if (sum == 0) {
            return vector.clone();
        }
        float length = (float) Math.sqrt(sum);
        float[] normalized = new float[vector.length];
        for (int i = 0; i < vector.length; i++) {
            normalized[i] = vector[i] / length;
        }
        return normalized;
    }

    /**
     * 两个向量维度不一致或任一为零向量时返回 0，避免 NaN 污染排序。
     */
    public static double cosine(float[] left, float[] right) {
        if (left == null || right == null || left.length == 0 || left.length != right.length) {
            return 0.0;
        }
        double dot = 0;
        double leftNorm = 0;
        double rightNorm = 0;
        for (int i = 0; i < left.length; i++) {
            dot += (double) left[i] * right[i];
            leftNorm += (double) left[i] * left[i];
            rightNorm += (double) right[i] * right[i];
        }
        if (leftNorm == 0 || rightNorm == 0) {
            return 0.0;
        }
        return dot / Math.sqrt(leftNorm * rightNorm);
    }

    public static String toJson(float[] vector) {
        StringBuilder json = new StringBuilder(vector.length * 10 + 2);
        json.append('[');
        for (int i = 0; i < vector.length; i++) {
            if (i > 0) {
                json.append(',');
            }
            json.append(Float.toString(vector[i]));
        }
        json.append(']');
        return json.toString();
    }
}
