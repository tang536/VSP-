package com.vsp.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 配置备份加密与脱敏。
 *
 * 导出前递归剔除 Cookie / 代理 / 令牌 / 密码 / API Key 等敏感字段，再用用户密码通过
 * PBKDF2-HMAC-SHA256 派生密钥、AES-256-GCM 加密为自描述 JSON 信封。导入时兼容旧版
 * 明文快照；新格式必须输入正确密码才能还原。
 */
final class ConfigBackup {
    static final String FORMAT = "vsp-config-encrypted";
    static final int VERSION = 1;
    static final int ITERATIONS = 150000;
    private static final int SALT_BYTES = 16;
    private static final int IV_BYTES = 12;
    private static final int KEY_BITS = 256;
    private static final int TAG_BITS = 128;
    private static final byte[] AAD = "vsp-config-encrypted-v1".getBytes(StandardCharsets.UTF_8);
    private static final SecureRandom RANDOM = new SecureRandom();

    private static final String[] SENSITIVE_TOKENS = {
            "cookie", "token", "secret", "password", "passwd", "passphrase", "pin",
            "apikey", "api_key", "authorization", "proxy", "credential", "session",
            "privatekey", "private_key", "signature", "bearer", "refresh_key",
            "access_key", "keystore"
    };

    private ConfigBackup() {
    }

    static boolean isSensitiveKey(String key) {
        if (key == null) return false;
        String k = key.toLowerCase(Locale.ROOT).replace("-", "_");
        for (String token : SENSITIVE_TOKENS) {
            if (k.contains(token)) return true;
        }
        return false;
    }

    /** 递归脱敏：删除敏感字段，保留配置快照里的其余数据。 */
    static JSONObject sanitize(JSONObject source) {
        if (source == null) return new JSONObject();
        try {
            return (JSONObject) sanitizeValue(source);
        } catch (Throwable t) {
            return new JSONObject();
        }
    }

    private static Object sanitizeValue(Object value) throws Exception {
        if (value instanceof JSONObject) {
            JSONObject obj = (JSONObject) value;
            JSONObject out = new JSONObject();
            Iterator<String> keys = obj.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                if (isSensitiveKey(key)) continue;
                Object v = obj.opt(key);
                if (v == null || v == JSONObject.NULL) continue;
                if (v instanceof JSONObject) {
                    JSONObject cleaned = (JSONObject) sanitizeValue(v);
                    if (cleaned.length() > 0) out.put(key, cleaned);
                } else if (v instanceof JSONArray) {
                    out.put(key, sanitizeValue(v));
                } else if (v instanceof String) {
                    String s = (String) v;
                    String lower = s.toLowerCase(Locale.ROOT);
                    if (lower.startsWith("enc1:") || s.contains("-----BEGIN")) continue;
                    out.put(key, s);
                } else {
                    out.put(key, v);
                }
            }
            return out;
        }
        if (value instanceof JSONArray) {
            JSONArray arr = (JSONArray) value;
            JSONArray out = new JSONArray();
            for (int i = 0; i < arr.length(); i++) {
                Object item = arr.opt(i);
                if (item == null || item == JSONObject.NULL) continue;
                if (item instanceof JSONObject) {
                    out.put(sanitizeValue(item));
                } else if (item instanceof JSONArray) {
                    out.put(sanitizeValue(item));
                } else {
                    out.put(item);
                }
            }
            return out;
        }
        return value;
    }

    /** 导出前清理并加密；返回可直接写入文件的 JSON 文本。 */
    static String encryptSnapshot(JSONObject snapshot, String password) throws Exception {
        if (password == null || password.isEmpty()) throw new Exception("备份密码不能为空");
        String plain = sanitize(snapshot).toString();
        return encryptText(plain, password);
    }

    static String encryptText(String plainText, String password) throws Exception {
        if (password == null || password.isEmpty()) throw new Exception("备份密码不能为空");
        byte[] salt = new byte[SALT_BYTES];
        RANDOM.nextBytes(salt);
        byte[] iv = new byte[IV_BYTES];
        RANDOM.nextBytes(iv);
        byte[] key = derive(password, salt, ITERATIONS);
        byte[] ct = crypt(Cipher.ENCRYPT_MODE, key, iv, plainText.getBytes(StandardCharsets.UTF_8));
        java.util.Arrays.fill(key, (byte) 0);
        JSONObject env = new JSONObject();
        env.put("format", FORMAT);
        env.put("version", VERSION);
        env.put("kdf", "PBKDF2WithHmacSHA256");
        env.put("iterations", ITERATIONS);
        env.put("salt", toHex(salt));
        env.put("iv", toHex(iv));
        env.put("ciphertext", toHex(ct));
        return env.toString();
    }

    static boolean isEncryptedEnvelope(String text) {
        if (text == null) return false;
        try {
            JSONObject o = new JSONObject(text.trim());
            return FORMAT.equals(o.optString("format", ""));
        } catch (Throwable t) {
            return false;
        }
    }

    static String decryptText(String text, String password) throws Exception {
        if (password == null || password.isEmpty()) throw new Exception("请输入备份密码");
        JSONObject env = new JSONObject(text.trim());
        if (!FORMAT.equals(env.optString("format", ""))) {
            throw new Exception("不是加密的 VSP 配置备份");
        }
        int iterations = env.optInt("iterations", ITERATIONS);
        if (iterations < 10000 || iterations > 2000000) throw new Exception("备份参数无效");
        byte[] salt = fromHex(env.optString("salt", ""));
        byte[] iv = fromHex(env.optString("iv", ""));
        byte[] ct = fromHex(env.optString("ciphertext", ""));
        if (salt.length < 8 || iv.length != IV_BYTES || ct.length == 0) {
            throw new Exception("备份文件已损坏");
        }
        byte[] key = derive(password, salt, iterations);
        try {
            byte[] plain = crypt(Cipher.DECRYPT_MODE, key, iv, ct);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (Throwable t) {
            throw new Exception("密码错误或备份文件已损坏");
        } finally {
            java.util.Arrays.fill(key, (byte) 0);
        }
    }

    private static byte[] derive(String password, byte[] salt, int iterations) throws Exception {
        PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, iterations, KEY_BITS);
        try {
            SecretKeyFactory f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            return f.generateSecret(spec).getEncoded();
        } finally {
            spec.clearPassword();
        }
    }

    private static byte[] crypt(int mode, byte[] key, byte[] iv, byte[] input) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(TAG_BITS, iv));
        cipher.updateAAD(AAD);
        return cipher.doFinal(input);
    }

    static String toHex(byte[] data) {
        StringBuilder sb = new StringBuilder(data.length * 2);
        for (byte b : data) sb.append(String.format(Locale.ROOT, "%02x", b & 0xff));
        return sb.toString();
    }

    static byte[] fromHex(String hex) throws Exception {
        if (hex == null) throw new Exception("备份字段缺失");
        String s = hex.trim();
        if ((s.length() & 1) != 0) throw new Exception("备份字段格式无效");
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int hi = Character.digit(s.charAt(i * 2), 16);
            int lo = Character.digit(s.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) throw new Exception("备份字段格式无效");
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }
}
