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
        
        if (!plain.isEmpty()) {
            saveProxy(prefs, plain);
        }
        return plain;
    }

                                  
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
