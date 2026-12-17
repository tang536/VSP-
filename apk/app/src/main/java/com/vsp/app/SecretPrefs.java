package com.vsp.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.Key;
import java.security.KeyStore;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * 代理地址等敏感配置的落盘保护。
 *
 * 使用 Android Keystore 里的 AES/GCM 密钥加密后存到独立的 {@code parse_proxy_enc}，
 * 格式为 {@code enc1:<base64(iv+ciphertext)>}；旧版本的明文 {@code parse_proxy}
 * 在读取时自动迁移并删除。Keystore 不可用（个别 ROM / 系统异常）时自动退回明文，
 * 保证设置不丢、应用不崩。
 */
final class SecretPrefs {
    static final String KEY_PLAIN = "parse_proxy";
    static final String KEY_ENC = "parse_proxy_enc";
    private static final String PREFIX = "enc1:";
    private static final String KEYSTORE = "AndroidKeyStore";
    private static final String ALIAS = "vsp_parse_proxy_key";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int IV_LENGTH = 12;
    private static final int TAG_BITS = 128;

    private SecretPrefs() {
    }

    /** 读取代理地址：优先解密 parse_proxy_enc，并把旧明文透明迁移为密文。 */
    static String loadProxy(SharedPreferences prefs, Context ctx) {
        if (prefs == null) return "";
        String enc = prefs.getString(KEY_ENC, "");
        if (enc != null && !enc.isEmpty()) {
            String dec = decrypt(enc);
            if (dec != null) {
                if (prefs.contains(KEY_PLAIN)) {
                    try {
                        prefs.edit().remove(KEY_PLAIN).apply();
                    } catch (Throwable ignored) {
                    }
                }
                return dec;
            }
        }
        String plain = prefs.getString(KEY_PLAIN, "");
        if (plain == null) plain = "";
        // 旧版本留下的明文：迁移到 Keystore 密文并删除明文；失败则继续保留明文。
        if (!plain.isEmpty()) {
            saveProxy(prefs, plain);
        }
        return plain;
    }

    /** 保存代理地址：成功则写密文并移除明文，失败则退回明文。 */
    static void saveProxy(SharedPreferences prefs, String plain) {
        if (prefs == null) return;
        String value = plain == null ? "" : plain;
        try {
            if (value.isEmpty()) {
                prefs.edit().remove(KEY_PLAIN).remove(KEY_ENC).apply();
                return;
            }
            String enc = encrypt(value);
            if (enc != null) {
                prefs.edit().putString(KEY_ENC, enc).remove(KEY_PLAIN).apply();
            } else {
                prefs.edit().putString(KEY_PLAIN, value).remove(KEY_ENC).apply();
            }
        } catch (Throwable t) {
            // 绝不因为偏好写入异常或 Keystore 故障丢配置
            try {
                prefs.edit().putString(KEY_PLAIN, value).remove(KEY_ENC).apply();
            } catch (Throwable ignored) {
            }
        }
    }

    static void clearProxy(SharedPreferences prefs) {
        if (prefs == null) return;
        try {
            prefs.edit().remove(KEY_PLAIN).remove(KEY_ENC).apply();
        } catch (Throwable ignored) {
        }
    }

    private static String encrypt(String plain) {
        if (plain == null || plain.isEmpty()) return null;
        try {
            SecretKey key = getOrCreateKey();
            if (key == null) return null;
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key);
            byte[] iv = cipher.getIV();
            if (iv == null || iv.length != IV_LENGTH) return null;
            byte[] ct = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            ByteArrayOutputStream out = new ByteArrayOutputStream(iv.length + ct.length);
            out.write(iv);
            out.write(ct);
            return PREFIX + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String decrypt(String stored) {
        if (stored == null || !stored.startsWith(PREFIX)) return null;
        try {
            byte[] all = Base64.decode(stored.substring(PREFIX.length()), Base64.NO_WRAP);
            if (all == null || all.length <= IV_LENGTH) return null;
            SecretKey key = getExistingKey();
            if (key == null) return null;
            byte[] iv = Arrays.copyOfRange(all, 0, IV_LENGTH);
            byte[] ct = Arrays.copyOfRange(all, IV_LENGTH, all.length);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            byte[] pt = cipher.doFinal(ct);
            return new String(pt, StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return null;
        }
    }

    private static SecretKey getExistingKey() {
        try {
            KeyStore ks = KeyStore.getInstance(KEYSTORE);
            ks.load(null);
            if (!ks.containsAlias(ALIAS)) return null;
            Key k = ks.getKey(ALIAS, null);
            return (k instanceof SecretKey) ? (SecretKey) k : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static SecretKey getOrCreateKey() {
        SecretKey existing = getExistingKey();
        if (existing != null) return existing;
        try {
            KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE);
            KeyGenParameterSpec spec = new KeyGenParameterSpec.Builder(ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .setRandomizedEncryptionRequired(true)
                    .build();
            kg.init(spec);
            return kg.generateKey();
        } catch (Throwable t) {
            // 个别设备/ROM 不支持 256 位时退回 128 位
            try {
                KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE);
                KeyGenParameterSpec spec = new KeyGenParameterSpec.Builder(ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(128)
                        .setRandomizedEncryptionRequired(true)
                        .build();
                kg.init(spec);
                return kg.generateKey();
            } catch (Throwable ignored) {
                return null;
            }
        }
    }
}
