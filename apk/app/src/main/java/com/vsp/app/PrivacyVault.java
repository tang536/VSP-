package com.vsp.app;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.Key;
import java.security.KeyStore;
import java.security.SecureRandom;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

 
                                     
  
                                                         
                                                       
                                      
 
final class PrivacyVault {
    private static final byte[] MAGIC = "VSPV1".getBytes(StandardCharsets.US_ASCII);
    private static final String TAG = "VSP";
    private static final String KEYSTORE = "AndroidKeyStore";
    private static final String ALIAS = "vsp_privacy_vault_key";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int CHUNK = 64 * 1024;
    private static final int IV_LENGTH = 12;
    private static final int TAG_BITS = 128;
    private static final int FILE_ID_LENGTH = 8;
    private static final SecureRandom RANDOM = new SecureRandom();

    private PrivacyVault() {
    }

    static boolean isEncrypted(File file) {
        if (file == null || !file.isFile() || file.length() < MAGIC.length) return false;
        InputStream in = null;
        try {
            in = new FileInputStream(file);
            byte[] head = new byte[MAGIC.length];
            int n = 0;
            while (n < head.length) {
                int r = in.read(head, n, head.length - n);
                if (r < 0) return false;
                n += r;
            }
            for (int i = 0; i < MAGIC.length; i++) {
                if (head[i] != MAGIC[i]) return false;
            }
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            closeQuietly(in);
        }
    }

                                                  
    static boolean encryptInto(File src, File dst) {
        if (src == null || dst == null || !src.isFile()) return false;
        if (isEncrypted(src)) {
            return src.renameTo(dst) || copyRaw(src, dst);
        }
        File tmp = new File(dst.getParentFile(), "." + dst.getName() + ".enc.tmp");
        try {
            SecretKey key = getOrCreateKey();
            encryptFileWithKey(src, tmp, key);
            return commitTemp(tmp, dst);
        } catch (Throwable t) {
            Log.w(TAG, "隐私文件加密失败: " + src.getName(), t);
            tmp.delete();
            return false;
        }
    }

                                    
    static boolean decryptInto(File src, File dst) {
        if (src == null || dst == null || !src.isFile()) return false;
        if (!isEncrypted(src)) {
            return src.renameTo(dst) || copyRaw(src, dst);
        }
        File tmp = new File(dst.getParentFile(), "." + dst.getName() + ".dec.tmp");
        try {
            SecretKey key = getExistingKey();
            if (key == null) return false;
            decryptFileWithKey(src, tmp, key);
            return commitTemp(tmp, dst);
        } catch (Throwable t) {
            Log.w(TAG, "隐私文件解密失败: " + src.getName(), t);
            tmp.delete();
            return false;
        }
    }

    static void encryptFileWithKey(File src, File dst, SecretKey key) throws Exception {
        InputStream in = null;
        OutputStream raw = null;
        try {
            in = new BufferedInputStream(new FileInputStream(src), CHUNK);
            raw = new BufferedOutputStream(new FileOutputStream(dst), CHUNK);
            encryptStream(in, raw, key);
            raw.flush();
        } finally {
            closeQuietly(in);
            closeQuietly(raw);
        }
    }

    static void decryptFileWithKey(File src, File dst, SecretKey key) throws Exception {
        InputStream in = null;
        OutputStream out = null;
        try {
            in = new BufferedInputStream(new FileInputStream(src), CHUNK);
            out = new BufferedOutputStream(new FileOutputStream(dst), CHUNK);
            decryptStream(in, out, key);
            out.flush();
        } finally {
            closeQuietly(in);
            closeQuietly(out);
        }
    }

    static void encryptStream(InputStream in, OutputStream out, SecretKey key) throws Exception {
        DataOutputStream dos = new DataOutputStream(out);
        byte[] fileId = new byte[FILE_ID_LENGTH];
        RANDOM.nextBytes(fileId);
        dos.write(MAGIC);
        dos.write(fileId);
        byte[] buf = new byte[CHUNK];
        int index = 0;
        while (true) {
            int n = fill(in, buf, 0, CHUNK);
            if (n <= 0) break;
            writeRecord(dos, key, fileId, index++, buf, n, false);
        }
        
        writeRecord(dos, key, fileId, index, buf, 0, true);
        dos.flush();
    }

    static void decryptStream(InputStream in, OutputStream out, SecretKey key) throws Exception {
        DataInputStream dis = new DataInputStream(in);
        byte[] head = new byte[MAGIC.length];
        dis.readFully(head);
        if (!matchesMagic(head)) throw new IOException("不是有效的隐私加密文件");
        byte[] fileId = new byte[FILE_ID_LENGTH];
        dis.readFully(fileId);
        int index = 0;
        while (true) {
            int plainLen = dis.readInt();
            if (plainLen < 0 || plainLen > CHUNK) throw new IOException("加密分块长度无效");
            byte[] iv = new byte[IV_LENGTH];
            dis.readFully(iv);
            int ctLen = dis.readInt();
            if (ctLen < TAG_BITS / 8 || ctLen > CHUNK + TAG_BITS / 8) {
                throw new IOException("加密分块长度无效");
            }
            byte[] ct = new byte[ctLen];
            dis.readFully(ct);
            boolean last = plainLen == 0;
            if (last && index == 0 && ctLen == TAG_BITS / 8) {
                
            } else if (last && ctLen != TAG_BITS / 8) {
                throw new IOException("结束块格式无效");
            }
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(buildAad(fileId, index, last));
            byte[] plain = cipher.doFinal(ct);
            if (last) {
                if (plain.length != 0) throw new IOException("结束块格式无效");
                break;
            }
            if (plain.length != plainLen) throw new IOException("分块长度不匹配");
            out.write(plain);
            index++;
        }
        if (in.read() != -1) throw new IOException("加密文件尾部存在多余数据");
        out.flush();
    }

    private static void writeRecord(DataOutputStream dos, SecretKey key, byte[] fileId,
                                    int index, byte[] buf, int len, boolean last)
            throws Exception {
        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        // AndroidKeyStore 默认要求随机 IV：调用方不能自带 IV，必须由 Keystore 生成后读取。
        cipher.init(Cipher.ENCRYPT_MODE, key);
        byte[] iv = cipher.getIV();
        if (iv == null || iv.length != IV_LENGTH) {
            throw new IOException("加密 IV 无效");
        }
        cipher.updateAAD(buildAad(fileId, index, last));
        byte[] ct = cipher.doFinal(buf, 0, len);
        dos.writeInt(len);
        dos.write(iv);
        dos.writeInt(ct.length);
        dos.write(ct);
    }

    private static byte[] buildAad(byte[] fileId, int index, boolean last) {
        byte[] aad = new byte[MAGIC.length + FILE_ID_LENGTH + 5];
        System.arraycopy(MAGIC, 0, aad, 0, MAGIC.length);
        System.arraycopy(fileId, 0, aad, MAGIC.length, FILE_ID_LENGTH);
        int p = MAGIC.length + FILE_ID_LENGTH;
        aad[p++] = (byte) (index >>> 24);
        aad[p++] = (byte) (index >>> 16);
        aad[p++] = (byte) (index >>> 8);
        aad[p++] = (byte) index;
        aad[p] = (byte) (last ? 1 : 0);
        return aad;
    }

    private static boolean matchesMagic(byte[] head) {
        if (head == null || head.length != MAGIC.length) return false;
        for (int i = 0; i < MAGIC.length; i++) if (head[i] != MAGIC[i]) return false;
        return true;
    }

    private static int fill(InputStream in, byte[] buf, int off, int len) throws IOException {
        int total = 0;
        while (total < len) {
            int r = in.read(buf, off + total, len - total);
            if (r < 0) break;
            total += r;
        }
        return total;
    }

    private static boolean commitTemp(File tmp, File dst) {
        if (tmp == null || !tmp.isFile()) return false;
        try {
            if (dst.exists() && !dst.delete()) {
                
                tmp.delete();
                return false;
            }
            if (tmp.renameTo(dst)) return true;
            if (copyRaw(tmp, dst)) {
                tmp.delete();
                return true;
            }
        } catch (Throwable ignored) {
        }
        tmp.delete();
        return false;
    }

    private static boolean copyRaw(File src, File dst) {
        InputStream in = null;
        OutputStream out = null;
        try {
            in = new FileInputStream(src);
            out = new FileOutputStream(dst);
            byte[] buf = new byte[CHUNK];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
            return true;
        } catch (Throwable t) {
            dst.delete();
            return false;
        } finally {
            closeQuietly(in);
            closeQuietly(out);
        }
    }

                                     
    static int migratePlainFiles(File dir) {
        if (dir == null || !dir.isDirectory()) return 0;
        File[] files = dir.listFiles();
        if (files == null) return 0;
        int count = 0;
        for (File f : files) {
            if (f == null || !f.isFile() || f.getName().startsWith(".")) continue;
            if (isEncrypted(f)) continue;
            File tmp = new File(dir, "." + f.getName() + ".mig.tmp");
            try {
                SecretKey key = getOrCreateKey();
                encryptFileWithKey(f, tmp, key);
                if (commitTemp(tmp, f)) {
                    
                    if (!isEncrypted(f) && tmp.exists()) {
                        
                    } else {
                        count++;
                    }
                } else {
                    tmp.delete();
                }
            } catch (Throwable t) {
                Log.w(TAG, "隐私文件加密迁移失败: " + f.getName(), t);
                tmp.delete();
            }
        }
        return count;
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

    private static SecretKey getOrCreateKey() throws Exception {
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
        } catch (Throwable first) {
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
        }
    }

    private static void closeQuietly(java.io.Closeable c) {
        if (c == null) return;
        try {
            c.close();
        } catch (Throwable ignored) {
        }
    }
}
