package com.vsp.app;

import android.os.Build;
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
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.Key;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

final class PrivacyVault {
    private static final byte[] MAGIC_V1 = "VSPV1".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] MAGIC_V2 = "VSPV2".getBytes(StandardCharsets.US_ASCII);
    private static final String TAG = "VSP";
    private static final String KEYSTORE = "AndroidKeyStore";
    private static final String ALIAS = "vsp_privacy_vault_key";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int CHUNK = 64 * 1024;
    private static final int IV_LENGTH = 12;
    private static final int TAG_BITS = 128;
    private static final int FILE_ID_LENGTH = 8;
    private static final int DATA_KEY_LENGTH = 32;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Object MIGRATION_LOCK = new Object();

    interface Progress {
        void onProgress(int percent);
    }

    private PrivacyVault() {
    }

    static boolean isEncrypted(File file) {
        byte[] head = readHead(file);
        return matchesMagic(head, MAGIC_V1) || matchesMagic(head, MAGIC_V2);
    }

    static boolean isLegacyEncrypted(File file) {
        return matchesMagic(readHead(file), MAGIC_V1);
    }

    private static byte[] readHead(File file) {
        if (file == null || !file.isFile() || file.length() < MAGIC_V1.length) return null;
        InputStream in = null;
        try {
            in = new FileInputStream(file);
            byte[] head = new byte[MAGIC_V1.length];
            int n = 0;
            while (n < head.length) {
                int r = in.read(head, n, head.length - n);
                if (r < 0) return null;
                n += r;
            }
            return head;
        } catch (Throwable t) {
            return null;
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
        return decryptInto(src, dst, null);
    }

    static boolean decryptInto(File src, File dst, Progress progress) {
        if (src == null || dst == null || !src.isFile()) return false;
        if (!isEncrypted(src)) {
            return src.renameTo(dst) || copyRaw(src, dst);
        }
        File tmp = new File(dst.getParentFile(), "." + dst.getName() + ".dec.tmp");
        try {
            SecretKey key = getExistingKey();
            if (key == null) return false;
            decryptFileWithKey(src, tmp, key, progress);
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
        decryptFileWithKey(src, dst, key, null);
    }

    static void decryptFileWithKey(File src, File dst, SecretKey key, Progress progress) throws Exception {
        InputStream in = null;
        OutputStream out = null;
        try {
            in = new BufferedInputStream(new FileInputStream(src), CHUNK);
            out = new BufferedOutputStream(new FileOutputStream(dst), CHUNK);
            decryptStream(in, out, key, src.length(), progress);
            if (progress != null) progress.onProgress(100);
            out.flush();
        } finally {
            closeQuietly(in);
            closeQuietly(out);
        }
    }

    static void encryptStream(InputStream in, OutputStream out, SecretKey wrapKey) throws Exception {
        DataOutputStream dos = new DataOutputStream(out);
        byte[] fileId = new byte[FILE_ID_LENGTH];
        RANDOM.nextBytes(fileId);
        byte[] dataKey = new byte[DATA_KEY_LENGTH];
        RANDOM.nextBytes(dataKey);
        try {
            SecretKeySpec dataSpec = new SecretKeySpec(dataKey, "AES");
            writeV2Header(dos, fileId, wrapKey, dataKey);
            byte[] buf = new byte[CHUNK];
            int index = 0;
            while (true) {
                int n = fill(in, buf, 0, CHUNK);
                if (n <= 0) break;
                writeRecordV2(dos, dataSpec, fileId, index++, buf, n, false);
            }
            writeRecordV2(dos, dataSpec, fileId, index, buf, 0, true);
            dos.flush();
        } finally {
            Arrays.fill(dataKey, (byte) 0);
        }
    }

    static void decryptStream(InputStream in, OutputStream out, SecretKey wrapKey) throws Exception {
        decryptStream(in, out, wrapKey, 0, null);
    }

    private static void decryptStream(InputStream in, OutputStream out, SecretKey wrapKey,
                                      long totalLength, Progress progress) throws Exception {
        DataInputStream dis = new DataInputStream(in);
        byte[] head = new byte[MAGIC_V1.length];
        dis.readFully(head);
        if (matchesMagic(head, MAGIC_V2)) {
            decryptV2Stream(dis, out, wrapKey, totalLength, progress);
        } else if (matchesMagic(head, MAGIC_V1)) {
            decryptV1Stream(dis, out, wrapKey, totalLength, progress);
        } else {
            throw new IOException("不是有效的隐私加密文件");
        }
        out.flush();
    }

    private static void writeV2Header(DataOutputStream dos, byte[] fileId,
                                      SecretKey wrapKey, byte[] dataKey) throws Exception {
        Cipher wrap = Cipher.getInstance(TRANSFORMATION);
        wrap.init(Cipher.ENCRYPT_MODE, wrapKey);
        byte[] wrapIv = wrap.getIV();
        if (wrapIv == null || wrapIv.length != IV_LENGTH) throw new IOException("加密 IV 无效");
        wrap.updateAAD(buildWrapAad(fileId));
        byte[] wrapped = wrap.doFinal(dataKey);
        dos.write(MAGIC_V2);
        dos.write(fileId);
        dos.write(wrapIv);
        dos.writeInt(wrapped.length);
        dos.write(wrapped);
    }

    private static void decryptV1Stream(DataInputStream dis, OutputStream out, SecretKey legacyKey,
                                        long totalLength, Progress progress) throws Exception {
        byte[] fileId = new byte[FILE_ID_LENGTH];
        dis.readFully(fileId);
        int index = 0;
        long processed = MAGIC_V1.length + FILE_ID_LENGTH;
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
            processed += 20L + ctLen;
            boolean last = plainLen == 0;
            if (last && ctLen != TAG_BITS / 8) throw new IOException("结束块格式无效");
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, legacyKey, new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(buildAad(MAGIC_V1, fileId, index, last));
            byte[] plain = cipher.doFinal(ct);
            if (last) {
                if (plain.length != 0) throw new IOException("结束块格式无效");
                break;
            }
            if (plain.length != plainLen) throw new IOException("分块长度不匹配");
            out.write(plain);
            index++;
            reportProgress(progress, processed, totalLength);
        }
        if (dis.read() != -1) throw new IOException("加密文件尾部存在多余数据");
    }

    private static void decryptV2Stream(DataInputStream dis, OutputStream out, SecretKey wrapKey,
                                        long totalLength, Progress progress) throws Exception {
        byte[] fileId = new byte[FILE_ID_LENGTH];
        dis.readFully(fileId);
        byte[] wrapIv = new byte[IV_LENGTH];
        dis.readFully(wrapIv);
        int wrappedLen = dis.readInt();
        if (wrappedLen < TAG_BITS / 8 || wrappedLen > 80) throw new IOException("密钥数据无效");
        byte[] wrapped = new byte[wrappedLen];
        dis.readFully(wrapped);
        Cipher wrap = Cipher.getInstance(TRANSFORMATION);
        wrap.init(Cipher.DECRYPT_MODE, wrapKey, new GCMParameterSpec(TAG_BITS, wrapIv));
        wrap.updateAAD(buildWrapAad(fileId));
        byte[] dataKey = wrap.doFinal(wrapped);
        if (dataKey.length != 16 && dataKey.length != 32) throw new IOException("密钥长度无效");
        SecretKeySpec dataSpec = new SecretKeySpec(dataKey, "AES");
        int index = 0;
        long processed = MAGIC_V2.length + FILE_ID_LENGTH + IV_LENGTH + 4L + wrappedLen;
        try {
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
                processed += 20L + ctLen;
                boolean last = plainLen == 0;
                if (last && ctLen != TAG_BITS / 8) throw new IOException("结束块格式无效");
                Cipher cipher = Cipher.getInstance(TRANSFORMATION);
                cipher.init(Cipher.DECRYPT_MODE, dataSpec, new GCMParameterSpec(TAG_BITS, iv));
                cipher.updateAAD(buildAad(MAGIC_V2, fileId, index, last));
                byte[] plain = cipher.doFinal(ct);
                if (last) {
                    if (plain.length != 0) throw new IOException("结束块格式无效");
                    break;
                }
                if (plain.length != plainLen) throw new IOException("分块长度不匹配");
                out.write(plain);
                index++;
                reportProgress(progress, processed, totalLength);
            }
            if (dis.read() != -1) throw new IOException("加密文件尾部存在多余数据");
        } finally {
            Arrays.fill(dataKey, (byte) 0);
        }
    }

    private static void writeRecordV2(DataOutputStream dos, SecretKeySpec keySpec, byte[] fileId,
                                      int index, byte[] buf, int len, boolean last) throws Exception {
        byte[] iv = new byte[IV_LENGTH];
        RANDOM.nextBytes(iv);
        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        cipher.init(Cipher.ENCRYPT_MODE, keySpec, new GCMParameterSpec(TAG_BITS, iv));
        cipher.updateAAD(buildAad(MAGIC_V2, fileId, index, last));
        byte[] ct = cipher.doFinal(buf, 0, len);
        dos.writeInt(len);
        dos.write(iv);
        dos.writeInt(ct.length);
        dos.write(ct);
    }

    private static byte[] buildAad(byte[] magic, byte[] fileId, int index, boolean last) {
        byte[] aad = new byte[magic.length + FILE_ID_LENGTH + 5];
        System.arraycopy(magic, 0, aad, 0, magic.length);
        System.arraycopy(fileId, 0, aad, magic.length, FILE_ID_LENGTH);
        int p = magic.length + FILE_ID_LENGTH;
        aad[p++] = (byte) (index >>> 24);
        aad[p++] = (byte) (index >>> 16);
        aad[p++] = (byte) (index >>> 8);
        aad[p++] = (byte) index;
        aad[p] = (byte) (last ? 1 : 0);
        return aad;
    }

    private static byte[] buildWrapAad(byte[] fileId) {
        byte[] aad = new byte[MAGIC_V2.length + FILE_ID_LENGTH];
        System.arraycopy(MAGIC_V2, 0, aad, 0, MAGIC_V2.length);
        System.arraycopy(fileId, 0, aad, MAGIC_V2.length, FILE_ID_LENGTH);
        return aad;
    }

    private static void reportProgress(Progress progress, long processed, long total) {
        if (progress == null || total <= 0) return;
        int pct = (int) Math.min(99, Math.max(0, processed * 100L / total));
        progress.onProgress(pct);
    }

    private static boolean matchesMagic(byte[] head, byte[] magic) {
        if (head == null || magic == null || head.length != magic.length) return false;
        for (int i = 0; i < magic.length; i++) if (head[i] != magic[i]) return false;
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

    private static boolean replaceFile(File tmp, File dst) {
        if (tmp == null || !tmp.isFile()) return false;
        if (dst != null && dst.exists() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                Files.move(tmp.toPath(), dst.toPath(),
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                return true;
            } catch (Throwable ignored) {
                try {
                    Files.move(tmp.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING);
                    return true;
                } catch (Throwable ignored2) {
                }
            }
        }
        return commitTemp(tmp, dst);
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
            if (isEncrypted(f)) {
                if (isLegacyEncrypted(f) && migrateLegacyToV2(f)) count++;
                continue;
            }
            File tmp = new File(dir, "." + f.getName() + ".mig.tmp");
            try {
                SecretKey key = getOrCreateKey();
                encryptFileWithKey(f, tmp, key);
                if (commitTemp(tmp, f)) {
                    if (isEncrypted(f) || !tmp.exists()) count++;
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

    private static boolean migrateLegacyToV2(File f) {
        if (f == null || !f.isFile()) return false;
        synchronized (MIGRATION_LOCK) {
            if (!isLegacyEncrypted(f)) return false;
            File tmp = new File(f.getParentFile(), "." + f.getName() + ".v2mig.tmp");
            try {
                SecretKey legacyKey = getExistingKey();
                if (legacyKey == null) return false;
                convertV1ToV2(f, tmp, legacyKey);
                if (replaceFile(tmp, f)) return true;
                tmp.delete();
                return false;
            } catch (Throwable t) {
                Log.w(TAG, "隐私文件加速迁移失败: " + f.getName(), t);
                tmp.delete();
                return false;
            }
        }
    }

    private static void convertV1ToV2(File src, File dst, SecretKey legacyKey) throws Exception {
        DataInputStream dis = null;
        DataOutputStream dos = null;
        OutputStream raw = null;
        byte[] dataKey = new byte[DATA_KEY_LENGTH];
        try {
            dis = new DataInputStream(new BufferedInputStream(new FileInputStream(src), CHUNK));
            byte[] head = new byte[MAGIC_V1.length];
            dis.readFully(head);
            if (!matchesMagic(head, MAGIC_V1)) throw new IOException("不是旧版隐私文件");
            byte[] fileId = new byte[FILE_ID_LENGTH];
            dis.readFully(fileId);
            RANDOM.nextBytes(dataKey);
            SecretKeySpec dataSpec = new SecretKeySpec(dataKey, "AES");
            raw = new BufferedOutputStream(new FileOutputStream(dst), CHUNK);
            dos = new DataOutputStream(raw);
            writeV2Header(dos, fileId, legacyKey, dataKey);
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
                Cipher cipher = Cipher.getInstance(TRANSFORMATION);
                cipher.init(Cipher.DECRYPT_MODE, legacyKey, new GCMParameterSpec(TAG_BITS, iv));
                cipher.updateAAD(buildAad(MAGIC_V1, fileId, index, last));
                byte[] plain = cipher.doFinal(ct);
                if (last) {
                    if (plain.length != 0) throw new IOException("结束块格式无效");
                    writeRecordV2(dos, dataSpec, fileId, index, plain, 0, true);
                    break;
                }
                if (plain.length != plainLen) throw new IOException("分块长度不匹配");
                writeRecordV2(dos, dataSpec, fileId, index++, plain, plain.length, false);
            }
            if (dis.read() != -1) throw new IOException("加密文件尾部存在多余数据");
            dos.flush();
        } finally {
            Arrays.fill(dataKey, (byte) 0);
            closeQuietly(dis);
            closeQuietly(dos);
            closeQuietly(raw);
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

    static Stream openStream(File file) throws Exception {
        return new Stream(file);
    }

    static final class Stream {
        private final byte[] magic;
        private final byte[] fileId;
        private final SecretKeySpec dataSpec;
        private final Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        private final java.io.RandomAccessFile raf;
        private final long[] recPos;
        private final long[] plainStart;
        private final long totalLength;
        private final java.util.LinkedHashMap<Integer, byte[]> cache =
                new java.util.LinkedHashMap<Integer, byte[]>(16, 0.75f, true) {
                    @Override
                    protected boolean removeEldestEntry(java.util.Map.Entry<Integer, byte[]> eldest) {
                        return size() > 24;
                    }
                };

        Stream(File file) throws Exception {
            if (file == null || !file.isFile()) throw new IOException("隐私文件不存在");
            raf = new java.io.RandomAccessFile(file, "r");
            try {
                long fileLen = raf.length();
                if (fileLen < MAGIC_V1.length + FILE_ID_LENGTH) throw new IOException("隐私文件头无效");
                byte[] head = new byte[MAGIC_V1.length];
                raf.readFully(head);
                SecretKey key;
                byte[] magicFound;
                long pos;
                if (matchesMagic(head, MAGIC_V2)) {
                    magicFound = MAGIC_V2;
                    fileId = new byte[FILE_ID_LENGTH];
                    raf.readFully(fileId);
                    byte[] wrapIv = new byte[IV_LENGTH];
                    raf.readFully(wrapIv);
                    int wrappedLen = raf.readInt();
                    if (wrappedLen < TAG_BITS / 8 || wrappedLen > 80) throw new IOException("密钥数据无效");
                    byte[] wrapped = new byte[wrappedLen];
                    raf.readFully(wrapped);
                    key = getExistingKey();
                    if (key == null) throw new IOException("隐私密钥不可用");
                    Cipher wrap = Cipher.getInstance(TRANSFORMATION);
                    wrap.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, wrapIv));
                    wrap.updateAAD(buildWrapAad(fileId));
                    byte[] dataKey = wrap.doFinal(wrapped);
                    if (dataKey.length != 16 && dataKey.length != 32) throw new IOException("密钥长度无效");
                    dataSpec = new SecretKeySpec(dataKey, "AES");
                    Arrays.fill(dataKey, (byte) 0);
                    pos = raf.getFilePointer();
                } else if (matchesMagic(head, MAGIC_V1)) {
                    magicFound = MAGIC_V1;
                    fileId = new byte[FILE_ID_LENGTH];
                    raf.readFully(fileId);
                    key = getExistingKey();
                    if (key == null) throw new IOException("隐私密钥不可用");
                    dataSpec = new SecretKeySpec(key.getEncoded(), "AES");
                    pos = raf.getFilePointer();
                } else {
                    throw new IOException("不是有效的隐私加密文件");
                }
                magic = magicFound;
                java.util.ArrayList<Long> offsets = new java.util.ArrayList<>();
                java.util.ArrayList<Long> starts = new java.util.ArrayList<>();
                long plainOffset = 0;
                int index = 0;
                while (pos < fileLen) {
                    raf.seek(pos);
                    if (pos + 20 > fileLen) throw new IOException("分块头不完整");
                    int plainLen = raf.readInt();
                    if (plainLen < 0 || plainLen > CHUNK) throw new IOException("分块长度无效");
                    raf.skipBytes(IV_LENGTH);
                    int ctLen = raf.readInt();
                    if (ctLen < TAG_BITS / 8 || ctLen > CHUNK + TAG_BITS / 8) {
                        throw new IOException("密文长度无效");
                    }
                    long next = pos + 20L + ctLen;
                    if (next > fileLen) throw new IOException("分块超出文件边界");
                    if (plainLen == 0) {
                        pos = next;
                        break;
                    }
                    offsets.add(pos);
                    starts.add(plainOffset);
                    plainOffset += plainLen;
                    pos = next;
                    index++;
                    if (index > 10_000_000) throw new IOException("分块数量异常");
                }
                recPos = new long[offsets.size()];
                plainStart = new long[starts.size()];
                for (int i = 0; i < recPos.length; i++) {
                    recPos[i] = offsets.get(i);
                    plainStart[i] = starts.get(i);
                }
                totalLength = plainOffset;
            } catch (Throwable t) {
                try { raf.close(); } catch (Throwable ignored) { }
                throw t;
            }
        }

        long length() {
            return totalLength;
        }

        synchronized int read(long position, byte[] dst, int off, int len) throws Exception {
            if (dst == null || len <= 0 || position >= totalLength || off < 0 || off + len > dst.length) return -1;
            if (position < 0) position = 0;
            int written = 0;
            while (written < len && position < totalLength) {
                int idx = Arrays.binarySearch(plainStart, position);
                if (idx < 0) idx = -idx - 2;
                if (idx < 0 || idx >= recPos.length) break;
                byte[] block = decryptBlock(idx);
                int blockOff = (int) (position - plainStart[idx]);
                int copy = Math.min(len - written, block.length - blockOff);
                if (copy <= 0) break;
                System.arraycopy(block, blockOff, dst, off + written, copy);
                position += copy;
                written += copy;
            }
            return written > 0 ? written : -1;
        }

        private byte[] decryptBlock(int index) throws Exception {
            byte[] cached = cache.get(index);
            if (cached != null) return cached;
            long rec = recPos[index];
            raf.seek(rec);
            int plainLen = raf.readInt();
            byte[] iv = new byte[IV_LENGTH];
            raf.readFully(iv);
            int ctLen = raf.readInt();
            byte[] ct = new byte[ctLen];
            raf.readFully(ct);
            cipher.init(Cipher.DECRYPT_MODE, dataSpec, new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(buildAad(magic, fileId, index, false));
            byte[] plain = cipher.doFinal(ct);
            if (plain.length != plainLen) throw new IOException("解密分块长度不匹配");
            cache.put(index, plain);
            return plain;
        }

        synchronized void close() {
            cache.clear();
            try { raf.close(); } catch (Throwable ignored) { }
        }
    }
}