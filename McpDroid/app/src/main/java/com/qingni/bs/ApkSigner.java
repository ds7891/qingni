package com.qingni.bs;

import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.jcajce.JcaX509CertificateHolder;
import org.bouncycastle.cms.CMSProcessableByteArray;
import org.bouncycastle.cms.CMSSignedData;
import org.bouncycastle.cms.CMSSignedDataGenerator;
import org.bouncycastle.cms.jcajce.JcaSignerInfoGeneratorBuilder;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.bouncycastle.operator.jcajce.JcaDigestCalculatorProviderBuilder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * APK 解包 / 重打包（含 resources.arsc 4 字节对齐）/ v1(JAR) + v2(APK Signature Scheme v2) 签名。
 * 纯 JVM 实现，不依赖 Android SDK，便于独立验证。
 */
public final class ApkSigner {

    private static final byte[] APK_SIG_BLOCK_MAGIC =
            "APK Sig Block 42".getBytes(StandardCharsets.US_ASCII);
    private static final int APK_SIGNATURE_SCHEME_V2_BLOCK_ID = 0x7109871a;
    private static final int SIG_RSA_SHA256 = 0x0103; // RSASSA-PKCS1-v1_5 with SHA2-256, CHUNKED_SHA256
    private static final int CHUNK_SIZE = 1024 * 1024;

    public static final class KeyMaterial {
        public final PrivateKey privateKey;
        public final X509Certificate certificate;
        public KeyMaterial(PrivateKey k, X509Certificate c) {
            privateKey = k; certificate = c;
        }
    }

    public static final class ZipItem {
        public final String name;
        public final byte[] data;
        public final boolean stored;
        public ZipItem(String name, byte[] data, boolean stored) {
            this.name = name; this.data = data; this.stored = stored;
        }
    }

    private ApkSigner() {}

    private static ByteBuffer le(int size) {
        return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static byte[] toBytes(ByteBuffer buf) {
        return buf.array();
    }

    private static byte[] concat(byte[]... arrays) {
        int len = 0;
        for (byte[] a : arrays) len += a.length;
        byte[] out = new byte[len];
        int off = 0;
        for (byte[] a : arrays) {
            System.arraycopy(a, 0, out, off, a.length);
            off += a.length;
        }
        return out;
    }

    public static KeyMaterial loadKey(String keystorePath, String storePass, String alias, String keyPass)
            throws Exception {
        File f = new File(keystorePath);
        if (!f.exists()) throw new IOException("签名文件不存在: " + keystorePath);
        KeyStore ks = null;
        for (String type : new String[]{"JKS", "PKCS12"}) {
            try {
                KeyStore tmp = KeyStore.getInstance(type);
                try (FileInputStream fis = new FileInputStream(f)) {
                    tmp.load(fis, storePass.toCharArray());
                }
                if (tmp.containsAlias(alias)) { ks = tmp; break; }
            } catch (Exception ignored) {
            }
        }
        if (ks == null) throw new Exception("无法加载签名文件或别名不存在: " + alias);
        PrivateKey key = (PrivateKey) ks.getKey(alias, keyPass.toCharArray());
        if (key == null) throw new Exception("别名密码错误或密钥不可读取: " + alias);
        Certificate cert = ks.getCertificate(alias);
        if (!(cert instanceof X509Certificate)) throw new Exception("别名对应的证书无效");
        return new KeyMaterial(key, (X509Certificate) cert);
    }

    /** 读取 APK 全部条目 */
    public static List<ZipItem> readApk(File apk) throws IOException {
        List<ZipItem> items = new ArrayList<>();
        try (ZipInputStream zis = new ZipInputStream(new FileInputStream(apk))) {
            ZipEntry e;
            while ((e = zis.getNextEntry()) != null) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = zis.read(buf)) > 0) bos.write(buf, 0, n);
                items.add(new ZipItem(e.getName(), bos.toByteArray(), e.getMethod() == ZipEntry.STORED));
                zis.closeEntry();
            }
        }
        return items;
    }

    /**
     * 纯 ZIP 方式检查 APK，不依赖 PackageManager（避免大 APK 触发 getPackageArchiveInfo 崩溃/断流）。
     * 返回包名、版本、条目统计、DEX、签名方案与证书指纹。
     */
    public static String inspect(File apk) throws IOException {
        if (!apk.exists()) return "文件不存在: " + apk.getAbsolutePath();
        StringBuilder sb = new StringBuilder();
        try (ZipFile zf = new ZipFile(apk)) {
            Enumeration<? extends ZipEntry> en = zf.entries();
            int total = 0, dex = 0;
            boolean hasManifest = false, hasArsc = false, hasV1 = false;
            long uncompressed = 0;
            List<String> dexNames = new ArrayList<>();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                total++;
                uncompressed += e.getSize();
                String n = e.getName();
                if (n.equals("AndroidManifest.xml")) hasManifest = true;
                if (n.equals("resources.arsc")) hasArsc = true;
                if (n.startsWith("META-INF/") && (n.endsWith(".RSA") || n.endsWith(".DSA") || n.endsWith(".EC"))) hasV1 = true;
                if (n.startsWith("classes") && n.endsWith(".dex")) { dex++; dexNames.add(n); }
            }
            sb.append("文件: ").append(apk.getName()).append('\n');
            sb.append("大小: ").append(String.format("%.2f MB", apk.length() / 1024.0 / 1024.0)).append('\n');
            sb.append("条目: ").append(total).append("  解压后: ")
                    .append(String.format("%.2f MB", uncompressed / 1024.0 / 1024.0)).append('\n');
            sb.append("AndroidManifest: ").append(hasManifest ? "有" : "缺").append("  resources.arsc: ")
                    .append(hasArsc ? "有" : "缺").append('\n');
            sb.append("DEX: ").append(dex).append(" 个").append(dex > 0 ? " (" + String.join(", ", dexNames) + ")" : "").append('\n');
            sb.append("v1 签名(JAR): ").append(hasV1 ? "有" : "无").append('\n');
            sb.append("v2 签名: ").append(hasV2Block(apk) ? "有" : "无").append('\n');
            // 从二进制 AXML 提取包名
            ZipEntry man = zf.getEntry("AndroidManifest.xml");
            if (man != null) {
                byte[] axml = readAll(zf.getInputStream(man));
                String pkg = extractPackageName(axml);
                if (pkg != null) sb.append("包名: ").append(pkg).append('\n');
            }
            sb.append("证书 SHA-256: ").append(certSha256(apk));
        }
        return sb.toString().trim();
    }

    /** 检测 APK 是否含 v2 签名块 */
    private static boolean hasV2Block(File apk) throws IOException {
        byte[] tail = new byte[64 * 1024];
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(apk, "r")) {
            long len = raf.length();
            int read = (int) Math.min(tail.length, len);
            raf.seek(len - read);
            raf.readFully(tail, 0, read);
        }
        // EOCD 中查找 v2 block magic "APK Sig Block 42"
        byte[] magic = "APK Sig Block 42".getBytes(StandardCharsets.US_ASCII);
        outer:
        for (int i = 0; i <= tail.length - magic.length; i++) {
            for (int j = 0; j < magic.length; j++) if (tail[i + j] != magic[j]) continue outer;
            return true;
        }
        return false;
    }

    /** 从二进制 AXML 中以 UTF-16LE 宽字符扫描候选包名，启发式选出真正的 package */
    private static String extractPackageName(byte[] axml) {
        // 按 UTF-16LE 解码（忽略奇数字节对齐噪声），提取点分小写标识
        String text = new String(axml, StandardCharsets.UTF_16LE);
        java.util.regex.Pattern pat = java.util.regex.Pattern.compile("[a-z][a-z0-9_]{0,40}(\\.[a-z0-9_]{1,40}){1,5}");
        java.util.regex.Matcher m = pat.matcher(text);
        java.util.LinkedHashSet<String> cands = new java.util.LinkedHashSet<>();
        while (m.find()) {
            String c = m.group();
            if (!c.startsWith("android.") && !c.startsWith("androidx.") && !c.startsWith("schemas.")
                    && !c.startsWith("java.") && !c.startsWith("kotlin.") && !c.startsWith("com.google.")) {
                cands.add(c);
            }
        }
        // 选作为最多其它候选前缀的候选（包名通常是 authorities/类名的前缀）
        String best = null; int bestScore = -1;
        for (String c : cands) {
            int score = 0;
            for (String o : cands) if (!o.equals(c) && o.startsWith(c + ".")) score++;
            if (score > bestScore || (score == bestScore && best != null && c.length() < best.length())) {
                best = c; bestScore = score;
            }
        }
        return best;
    }

    private static boolean isPackageLike(String s) {
        if (s.length() < 3 || s.length() > 120) return false;
        if (s.indexOf('.') < 0 || s.startsWith(".") || s.endsWith(".")) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '.' || c == '_')) return false;
        }
        return s.contains(".");
    }

    /** 从 v1 签名 CERT.RSA 提取证书 SHA-256；无 v1 时提示 */
    private static String certSha256(File apk) {
        try (ZipFile zf = new ZipFile(apk)) {
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                String n = e.getName();
                if (n.startsWith("META-INF/") && (n.endsWith(".RSA") || n.endsWith(".DSA") || n.endsWith(".EC"))) {
                    byte[] cert = readAll(zf.getInputStream(e));
                    CMSSignedData cms = new CMSSignedData(new ByteArrayInputStream(cert));
                    for (Object holder : cms.getCertificates().getMatches(null)) {
                        java.security.cert.Certificate c = (java.security.cert.Certificate) holder;
                        byte[] md = MessageDigest.getInstance("SHA-256").digest(c.getEncoded());
                        return hex(md).substring(0, 64);
                    }
                }
            }
        } catch (Throwable t) {
            return "无法提取(" + t.getClass().getSimpleName() + ")";
        }
        return "无 v1 证书";
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toByteArray();
    }

    /** 解包 APK 到目录 */
    public static int unpack(File apk, File outDir) throws IOException {
        outDir.mkdirs();
        int count = 0;
        try (ZipInputStream zis = new ZipInputStream(new FileInputStream(apk))) {
            ZipEntry e;
            while ((e = zis.getNextEntry()) != null) {
                String entryName = e.getName();
                if (entryName == null || entryName.isEmpty() || entryName.equals(".")
                        || entryName.equals("./")) {
                    zis.closeEntry();
                    continue;
                }
                File dest = new File(outDir, entryName);
                String canon = dest.getCanonicalPath();
                String root = outDir.getCanonicalPath();
                if (!canon.startsWith(root + File.separator)) {
                    zis.closeEntry();
                    continue;
                }
                if (e.isDirectory()) {
                    dest.mkdirs();
                } else {
                    if (dest.isDirectory()) {
                        zis.closeEntry();
                        continue;
                    }
                    dest.getParentFile().mkdirs();
                    try (FileOutputStream fos = new FileOutputStream(dest)) {
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = zis.read(buf)) > 0) fos.write(buf, 0, n);
                    }
                    count++;
                }
                zis.closeEntry();
            }
        }
        return count;
    }

    /** 将目录重新打包为 APK，resources.arsc 不压缩并 4 字节对齐 */
    public static void repack(File srcDir, File outApk) throws IOException {
        List<ZipItem> items = new ArrayList<>();
        collectDir(srcDir, srcDir, items);
        writeApk(items, outApk);
    }

    private static void collectDir(File root, File dir, List<ZipItem> out) throws IOException {
        File[] files = dir.listFiles();
        if (files == null) return;
        java.util.Arrays.sort(files);
        for (File f : files) {
            String rel = root.toPath().relativize(f.toPath()).toString().replace(File.separatorChar, '/');
            if (f.isDirectory()) {
                out.add(new ZipItem(rel + "/", new byte[0], true));
                collectDir(root, f, out);
            } else {
                byte[] data = new byte[(int) f.length()];
                try (FileInputStream fis = new FileInputStream(f)) {
                    int off = 0, n;
                    while (off < data.length && (n = fis.read(data, off, data.length - off)) > 0) off += n;
                }
                out.add(new ZipItem(rel, data, rel.equals("resources.arsc")));
            }
        }
    }

    private static byte[] deflate(byte[] data) {
        java.util.zip.Deflater def = new java.util.zip.Deflater(java.util.zip.Deflater.DEFAULT_COMPRESSION, true); // nowrap: raw DEFLATE
        try {
            def.setInput(data);
            def.finish();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            while (!def.finished()) {
                int n = def.deflate(buf);
                if (n > 0) bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        } finally {
            def.end();
        }
    }

    private static void putU16(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xff);
        b[off + 1] = (byte) ((v >> 8) & 0xff);
    }

    /**
     * 自实现 ZIP 写入器：按绝对偏移对 STORED 条目（如 resources.arsc）做 4 字节对齐，
     * 满足 zipalign -p 4 与 Android 11+ 对未压缩资源对齐的要求。
     */
    public static void writeApk(List<ZipItem> items, File outApk) throws IOException {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        ByteArrayOutputStream central = new ByteArrayOutputStream();
        int offset = 0;
        int count = 0;
        for (ZipItem it : items) {
            byte[] name = it.name.getBytes(StandardCharsets.UTF_8);
            boolean stored = it.stored;
            CRC32 crc = new CRC32();
            crc.update(it.data);
            long crcVal = crc.getValue();
            byte[] payload = stored ? it.data : deflate(it.data);
            int method = stored ? 0 : 8;

            // 本地头起始 offset，数据起始 = offset + 30 + name.length + extra.length，需 4 字节对齐
            int base = offset + 30 + name.length;
            int need = (4 - (base % 4)) % 4;
            byte[] extra;
            if (stored && need != 0) {
                int extraLen = need + 4; // ID(2)+size(2)+padding(need)
                extra = new byte[extraLen];
                extra[0] = (byte) 0x35; extra[1] = (byte) 0xD9; // zipalign padding ID
                putU16(extra, 2, extraLen - 4);
                // 其余字节为 0 padding
            } else {
                extra = new byte[0];
            }

            int localOffset = offset;
            byte[] lh = new byte[30];
            putU32(lh, 0, 0x04034b50);
            putU16(lh, 4, 20);
            putU16(lh, 6, 0x0800); // UTF-8
            putU16(lh, 8, method);
            putU16(lh, 10, 0); putU16(lh, 12, 0x0021);
            putU32(lh, 14, (int) crcVal);
            putU32(lh, 18, payload.length);
            putU32(lh, 22, it.data.length);
            putU16(lh, 26, name.length);
            putU16(lh, 28, extra.length);
            body.write(lh); body.write(name); body.write(extra); body.write(payload);

            byte[] ch = new byte[46];
            putU32(ch, 0, 0x02014b50);
            putU16(ch, 4, 20); putU16(ch, 6, 20);
            putU16(ch, 8, 0x0800);
            putU16(ch, 10, method);
            putU16(ch, 12, 0); putU16(ch, 14, 0x0021);
            putU32(ch, 16, (int) crcVal);
            putU32(ch, 20, payload.length);
            putU32(ch, 24, it.data.length);
            putU16(ch, 28, name.length);
            putU16(ch, 30, 0); // central extra 不参与对齐
            putU16(ch, 32, 0); putU16(ch, 34, 0); putU16(ch, 36, 0);
            putU32(ch, 38, 0);
            putU32(ch, 42, localOffset);
            central.write(ch); central.write(name);

            offset += lh.length + name.length + extra.length + payload.length;
            count++;
        }
        int cdOffset = offset;
        int cdSize = central.size();
        byte[] eocd = new byte[22];
        putU32(eocd, 0, 0x06054b50);
        putU16(eocd, 4, 0); putU16(eocd, 6, 0);
        putU16(eocd, 8, count); putU16(eocd, 10, count);
        putU32(eocd, 12, cdSize);
        putU32(eocd, 16, cdOffset);
        putU16(eocd, 20, 0);
        try (FileOutputStream fos = new FileOutputStream(outApk)) {
            fos.write(body.toByteArray());
            fos.write(central.toByteArray());
            fos.write(eocd);
        }
    }

    private static boolean isV1SignatureFile(String name) {
        String u = name.toUpperCase(java.util.Locale.ROOT);
        if (!u.startsWith("META-INF/")) return false;
        String rest = u.substring("META-INF/".length());
        if (rest.contains("/")) return false;
        return rest.equals("MANIFEST.MF") || rest.endsWith(".SF") || rest.endsWith(".RSA")
                || rest.endsWith(".DSA") || rest.endsWith(".EC") || rest.startsWith("SIG-");
    }

    private static String sha256Base64(byte[] data) throws Exception {
        return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(data));
    }

    /** 按 JAR 规范折行（每行不超过 72 字节） */
    private static String wrapLine(String line) {
        byte[] bytes = line.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= 72) return line;
        StringBuilder sb = new StringBuilder();
        int offset = 0;
        boolean first = true;
        while (offset < bytes.length) {
            int max = first ? 72 : 71; // 续行首字符为空格
            int len = Math.min(max, bytes.length - offset);
            while (len > 0 && offset + len < bytes.length && (bytes[offset + len] & 0xC0) == 0x80) len--;
            String chunk = new String(bytes, offset, len, StandardCharsets.UTF_8);
            if (first) sb.append(chunk);
            else sb.append("\r\n ").append(chunk);
            offset += len;
            first = false;
        }
        return sb.toString();
    }

    /** v1 (JAR) 签名：生成 MANIFEST.MF / CERT.SF / CERT.RSA */
    public static byte[] signV1(byte[] apkBytes, KeyMaterial km) throws Exception {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(apkBytes))) {
            ZipEntry e;
            while ((e = zis.getNextEntry()) != null) {
                if (!e.isDirectory() && !isV1SignatureFile(e.getName())) {
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = zis.read(buf)) > 0) bos.write(buf, 0, n);
                    entries.put(e.getName(), bos.toByteArray());
                }
                zis.closeEntry();
            }
        }
        StringBuilder mf = new StringBuilder("Manifest-Version: 1.0\r\nCreated-By: ApkSigner 1.0\r\n\r\n");
        StringBuilder sfSections = new StringBuilder();

        for (Map.Entry<String, byte[]> en : entries.entrySet()) {
            String section = "Name: " + wrapLine(en.getKey()) + "\r\n"
                    + "SHA-256-Digest: " + sha256Base64(en.getValue()) + "\r\n\r\n";
            mf.append(section);
            // CERT.SF 中每个段的摘要是该段在 MANIFEST.MF 中的字节（含 Name 头）
            sfSections.append("Name: ").append(wrapLine(en.getKey())).append("\r\n")
                    .append("SHA-256-Digest: ").append(sha256Base64(section.getBytes(StandardCharsets.UTF_8)))
                    .append("\r\n\r\n");
        }
        String manifestStr = mf.toString();
        String mainAttrs = "Manifest-Version: 1.0\r\nCreated-By: ApkSigner 1.0\r\n\r\n";
        String sfStr = "Signature-Version: 1.0\r\nCreated-By: ApkSigner 1.0\r\n"
                + "SHA-256-Digest-Manifest: " + sha256Base64(manifestStr.getBytes(StandardCharsets.UTF_8))
                + "\r\nSHA-256-Digest-Manifest-Main-Attributes: " + sha256Base64(mainAttrs.getBytes(StandardCharsets.UTF_8))
                + "\r\n\r\n" + sfSections;

        ContentSigner contentSigner = new JcaContentSignerBuilder("SHA256withRSA")
                .build(km.privateKey);
        CMSSignedDataGenerator gen = new CMSSignedDataGenerator();
        gen.addSignerInfoGenerator(new JcaSignerInfoGeneratorBuilder(
                new JcaDigestCalculatorProviderBuilder().build())
                .build(contentSigner, km.certificate));
        gen.addCertificate(new JcaX509CertificateHolder(km.certificate));
        CMSSignedData cms = gen.generate(
                new CMSProcessableByteArray(sfStr.getBytes(StandardCharsets.UTF_8)), false);
        byte[] certRsa = cms.getEncoded();

        List<ZipItem> out = new ArrayList<>();
        for (Map.Entry<String, byte[]> en : entries.entrySet()) {
            out.add(new ZipItem(en.getKey(), en.getValue(), en.getKey().equals("resources.arsc")));
        }
        out.add(new ZipItem("META-INF/MANIFEST.MF", manifestStr.getBytes(StandardCharsets.UTF_8), false));
        out.add(new ZipItem("META-INF/CERT.SF", sfStr.getBytes(StandardCharsets.UTF_8), false));
        out.add(new ZipItem("META-INF/CERT.RSA", certRsa, false));
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        File tmp = File.createTempFile("apksignerv1", ".apk");
        tmp.deleteOnExit();
        writeApk(out, tmp);
        byte[] result = new byte[(int) tmp.length()];
        try (FileInputStream fis = new FileInputStream(tmp)) {
            int off = 0, n;
            while (off < result.length && (n = fis.read(result, off, result.length - off)) > 0) off += n;
        }
        tmp.delete();
        return result;
    }

    private static int findEocd(byte[] apk) throws IOException {
        int min = Math.max(0, apk.length - 65557);
        for (int i = apk.length - 22; i >= min; i--) {
            if ((apk[i] & 0xff) == 0x50 && (apk[i + 1] & 0xff) == 0x4b
                    && (apk[i + 2] & 0xff) == 0x05 && (apk[i + 3] & 0xff) == 0x06) {
                int commentLen = ((apk[i + 20] & 0xff) | ((apk[i + 21] & 0xff) << 8));
                if (i + 22 + commentLen == apk.length) return i;
            }
        }
        throw new IOException("找不到 ZIP EOCD");
    }

    private static int u32(byte[] b, int off) {
        return (b[off] & 0xff) | ((b[off + 1] & 0xff) << 8)
                | ((b[off + 2] & 0xff) << 16) | ((b[off + 3] & 0xff) << 24);
    }

    private static void putU32(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xff);
        b[off + 1] = (byte) ((v >> 8) & 0xff);
        b[off + 2] = (byte) ((v >> 16) & 0xff);
        b[off + 3] = (byte) ((v >> 24) & 0xff);
    }

    private static void putU64(ByteBuffer buf, long v) {
        buf.putLong(v);
    }

    /** 定位已有 APK Signing Block 起始偏移（无则返回 -1） */
    private static int findSigningBlockStart(byte[] apk, int cdOffset) {
        if (cdOffset < 32) return -1;
        int magicOff = cdOffset - 16;
        for (int i = 0; i < 16; i++) {
            if (apk[magicOff + i] != APK_SIG_BLOCK_MAGIC[i]) return -1;
        }
        long size = (apk[magicOff - 8] & 0xffL) | ((apk[magicOff - 7] & 0xffL) << 8)
                | ((apk[magicOff - 6] & 0xffL) << 16) | ((apk[magicOff - 5] & 0xffL) << 24)
                | ((apk[magicOff - 4] & 0xffL) << 32) | ((apk[magicOff - 3] & 0xffL) << 40)
                | ((apk[magicOff - 2] & 0xffL) << 48) | ((apk[magicOff - 1] & 0xffL) << 56);
        if (size < 24 || size > cdOffset - 8) return -1;
        // magic 起始于 cdOffset-16；其前 8 字节为末尾 size 字段；
        // block 总长 = 8(起始 size) + blockSize，故 sbStart = cdOffset - blockSize - 8
        int sbStart = (int) (cdOffset - size - 8);
        if (sbStart < 0) return -1;
        long size2 = (apk[sbStart] & 0xffL) | ((apk[sbStart + 1] & 0xffL) << 8)
                | ((apk[sbStart + 2] & 0xffL) << 16) | ((apk[sbStart + 3] & 0xffL) << 24)
                | ((apk[sbStart + 4] & 0xffL) << 32) | ((apk[sbStart + 5] & 0xffL) << 40)
                | ((apk[sbStart + 6] & 0xffL) << 48) | ((apk[sbStart + 7] & 0xffL) << 56);
        if (size2 != size) return -1;
        return sbStart;
    }

    private static byte[] stripSigningBlock(byte[] apk) throws IOException {
        int eocd = findEocd(apk);
        int cdOffset = u32(apk, eocd + 16);
        int sbStart = findSigningBlockStart(apk, cdOffset);
        if (sbStart < 0) return apk;
        int cdSize = u32(apk, eocd + 12);
        int newCdOffset = sbStart;
        byte[] eocdCopy = java.util.Arrays.copyOfRange(apk, eocd, apk.length);
        putU32(eocdCopy, 16, newCdOffset);
        return concat(java.util.Arrays.copyOfRange(apk, 0, sbStart),
                java.util.Arrays.copyOfRange(apk, cdOffset, cdOffset + cdSize), eocdCopy);
    }

    /** 对 ZIP 的三个section计算 chunked SHA-256 摘要 */
    private static byte[] computeContentDigest(byte[] apk, int entriesEnd, int cdStart, int cdEnd,
                                                int eocdStart, int eocdEnd) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        ByteArrayOutputStream allChunks = new ByteArrayOutputStream();
        int[][] sections = {{0, entriesEnd}, {cdStart, cdEnd}, {eocdStart, eocdEnd}};
        for (int[] sec : sections) {
            int start = sec[0], end = sec[1];
            int chunkCount = (end - start + CHUNK_SIZE - 1) / CHUNK_SIZE;
            for (int c = 0; c < chunkCount; c++) {
                int from = start + c * CHUNK_SIZE;
                int to = Math.min(end, from + CHUNK_SIZE);
                md.reset();
                md.update((byte) 0xa5);
                md.update(le(4).putInt(to - from).array());
                md.update(apk, from, to - from);
                allChunks.write(md.digest());
            }
        }
        md.reset();
        md.update((byte) 0x5a);
        md.update(le(4).putInt(chunkCountTotal(sections)).array());
        md.update(allChunks.toByteArray());
        return md.digest();
    }

    private static int chunkCountTotal(int[][] sections) {
        int total = 0;
        for (int[] sec : sections) total += (sec[1] - sec[0] + CHUNK_SIZE - 1) / CHUNK_SIZE;
        return total;
    }

    private static byte[] lengthPrefixed(byte[] data) {
        return concat(le(4).putInt(data.length).array(), data);
    }

    /** length-prefixed sequence of length-prefixed items */
    private static byte[] lengthPrefixedSequence(List<byte[]> items) {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        for (byte[] item : items) {
            byte[] lp = lengthPrefixed(item);
            bos.write(lp, 0, lp.length);
        }
        return lengthPrefixed(bos.toByteArray());
    }

    /** v2 (APK Signature Scheme v2) 签名，输入需先完成 v1 签名 */
    public static byte[] signV2(byte[] signedV1Apk, KeyMaterial km) throws Exception {
        int eocd = findEocd(signedV1Apk);
        int cdOffset = u32(signedV1Apk, eocd + 16);
        int cdSize = u32(signedV1Apk, eocd + 12);
        int cdEnd = cdOffset + cdSize;

        // EOCD 中 Central Directory 偏移字段在摘要计算时保持不变（即不含 Signing Block 的偏移）
        byte[] digest = computeContentDigest(signedV1Apk, cdOffset, cdOffset, cdEnd, eocd, signedV1Apk.length);

        // 1. digests
        ByteBuffer digestEntry = le(8 + digest.length);
        digestEntry.putInt(SIG_RSA_SHA256).putInt(digest.length).put(digest);
        byte[] digests = lengthPrefixedSequence(java.util.Collections.singletonList(toBytes(digestEntry)));

        // 2. certificates: length-prefixed sequence of length-prefixed X.509 certs
        byte[] certDer = km.certificate.getEncoded();
        byte[] certificates = lengthPrefixedSequence(java.util.Collections.singletonList(certDer));

        // 3. additional attributes (空)
        byte[] attrs = new byte[0];

        byte[] signedData = concat(digests, certificates, lengthPrefixed(attrs));

        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(km.privateKey);
        sig.update(signedData);
        byte[] signature = sig.sign();

        ByteBuffer sigEntry = le(8 + signature.length);
        sigEntry.putInt(SIG_RSA_SHA256).putInt(signature.length).put(signature);
        byte[] pubKey = km.certificate.getPublicKey().getEncoded();
        byte[] signer = concat(
                lengthPrefixed(signedData),
                lengthPrefixedSequence(java.util.Collections.singletonList(toBytes(sigEntry))),
                lengthPrefixed(pubKey)
        );
        byte[] v2BlockValue = lengthPrefixedSequence(java.util.Collections.singletonList(signer));

        // APK Signing Block: size(u64) | pairLen(u64) | id(u32) | value | size(u64) | magic(16)
        int pairLen = 4 + v2BlockValue.length;
        long blockSize = 8 + pairLen + 8 + APK_SIG_BLOCK_MAGIC.length; // 不含起始 8 字节 size
        ByteBuffer block = le((int) (8 + blockSize));
        putU64(block, blockSize);
        putU64(block, pairLen);
        block.putInt(APK_SIGNATURE_SCHEME_V2_BLOCK_ID).put(v2BlockValue);
        putU64(block, blockSize);
        block.put(APK_SIG_BLOCK_MAGIC);
        byte[] signingBlock = toBytes(block);

        // 写入最终 APK，并修正 EOCD 中的 CD 偏移（加上 signingBlock 长度）
        byte[] eocdCopy = java.util.Arrays.copyOfRange(signedV1Apk, eocd, signedV1Apk.length);
        putU32(eocdCopy, 16, cdOffset + signingBlock.length);
        return concat(java.util.Arrays.copyOfRange(signedV1Apk, 0, cdOffset),
                signingBlock,
                java.util.Arrays.copyOfRange(signedV1Apk, cdOffset, cdEnd),
                eocdCopy);
    }

    /** 一键完成：去旧签名 -> v1 -> v2 -> 写出 */
    public static void sign(String inputApk, String keystore, String storePass,
                            String alias, String keyPass, String outputApk) throws Exception {
        KeyMaterial km = loadKey(keystore, storePass, alias, keyPass);
        byte[] raw = stripSigningBlock(java.nio.file.Files.readAllBytes(new File(inputApk).toPath()));
        byte[] v1 = signV1(raw, km);
        byte[] v2 = signV2(v1, km);
        try (FileOutputStream fos = new FileOutputStream(outputApk)) {
            fos.write(v2);
        }
    }
}
