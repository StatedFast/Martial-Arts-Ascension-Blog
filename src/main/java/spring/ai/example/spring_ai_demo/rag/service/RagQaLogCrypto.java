package spring.ai.example.spring_ai_demo.rag.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import spring.ai.example.spring_ai_demo.rag.config.RagQaLogProperties;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/**
 * RAG 问答日志的字段级加密。
 *
 * <p>每次加密生成新的 12 字节随机 IV，输出格式为 {@code v1:base64(iv):base64(ciphertext)}；
 * 使用 AES-256-GCM 同时保证机密性与完整性。会话标识另用 HMAC-SHA256 做不可逆化。
 */
@Component
public class RagQaLogCrypto {

    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final String VERSION = "v1";
    private static final int IV_LENGTH = 12;
    private static final int TAG_BITS = 128;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final SecretKeySpec encryptionKey;
    private final SecretKeySpec hmacKey;

    public RagQaLogCrypto(RagQaLogProperties properties,
                          @Value("${jwt.secret:}") String jwtSecret) {
        String material = properties.getEncryptionKey();
        if (material == null || material.isBlank()) {
            material = jwtSecret;
        }
        if (material == null || material.isBlank()) {
            throw new IllegalStateException("RAG 问答日志加密密钥未配置：请设置 RAG_QA_LOG_KEY 或 jwt.secret");
        }
        try {
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            byte[] aesKey = sha256.digest(("rag-qa-log|aes|v1|" + material).getBytes(StandardCharsets.UTF_8));
            byte[] macKey = sha256.digest(("rag-qa-log|hmac|v1|" + material).getBytes(StandardCharsets.UTF_8));
            this.encryptionKey = new SecretKeySpec(aesKey, "AES");
            this.hmacKey = new SecretKeySpec(macKey, "HmacSHA256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("当前 JDK 不支持 RAG 问答日志所需算法", e);
        }
    }

    /** 加密一段非空文本；null 或空字符串返回 null，表示不保存该字段。 */
    public String encrypt(String plaintext) {
        if (plaintext == null || plaintext.isEmpty()) {
            return null;
        }
        try {
            byte[] iv = new byte[IV_LENGTH];
            RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, encryptionKey, new GCMParameterSpec(TAG_BITS, iv));
            byte[] ciphertext = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            Base64.Encoder base64 = Base64.getEncoder();
            return VERSION + ":" + base64.encodeToString(iv) + ":" + base64.encodeToString(ciphertext);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("RAG 问答日志加密失败", e);
        }
    }

    /** 解密 {@link #encrypt(String)} 产生的文本；空值返回 null。 */
    public String decrypt(String payload) {
        if (payload == null || payload.isBlank()) {
            return null;
        }
        try {
            String[] parts = payload.split(":", 3);
            if (parts.length != 3 || !VERSION.equals(parts[0])) {
                throw new IllegalArgumentException("unsupported ciphertext version");
            }
            byte[] iv = Base64.getDecoder().decode(parts[1]);
            byte[] ciphertext = Base64.getDecoder().decode(parts[2]);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, encryptionKey, new GCMParameterSpec(TAG_BITS, iv));
            return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalStateException("RAG 问答日志解密失败，可能 RAG_QA_LOG_KEY 已变更", e);
        }
    }

    /** 对会话标识做不可逆 HMAC，避免把原始前端 conversationId 落库。 */
    public String hmac(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(hmacKey);
            return HexFormat.of().formatHex(mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("RAG 问答日志会话标识摘要失败", e);
        }
    }
}
