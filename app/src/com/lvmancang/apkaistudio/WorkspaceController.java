package com.lvmancang.apkaistudio;

import java.io.File;
import java.io.FileInputStream;
import java.security.MessageDigest;
import java.util.ArrayList;

/** 工作区/文件纯逻辑（名字净化、哈希、dex 序、目录大小、加固识别等）。
 * 自 MainActivity 逐字抽出，行为不变；MainActivity/Bridge 保留同名委托。 */
final class WorkspaceController {
    private WorkspaceController() {}

    static String sanitizeName(String name) {
        if (name == null) name = "";
        name = name.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) name = name.substring(slash + 1);
        name = name.replaceAll("[\\x00-\\x1f<>:\"|?*]", "_").trim();
        if (name.isEmpty() || name.equals(".") || name.equals(".."))
            name = "shared.apk";
        if (!name.toLowerCase().endsWith(".apk")) name = name + ".apk";
        if (name.length() > 120)
            name = name.substring(0, 116) + ".apk";
        return name;
    }

    static String sha256Hex(File f) throws Exception {
        java.security.MessageDigest md =
                java.security.MessageDigest.getInstance("SHA-256");
        java.io.InputStream in = new java.io.FileInputStream(f);
        try {
            byte[] buf = new byte[65536]; int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        } finally { in.close(); }
        StringBuilder hex = new StringBuilder();
        for (byte b : md.digest()) hex.append(String.format("%02x", b));
        return hex.toString();
    }

    static boolean isCompleteWs(File dir) {
        return dir.isDirectory() && !isSymlink(dir)
                && new File(dir, ".opened").isFile()
                && new File(dir, ".orig_hashes").isFile();
    }

    static String backupTimestamp() {
        return new java.text.SimpleDateFormat("yyyyMMdd-HHmmss",
                java.util.Locale.US).format(new java.util.Date())
                + "-" + (System.nanoTime() & 0xfffff);
    }

    static File uniqueChildDir(File parent, String base) {
        for (int i = 0; i < 100; i++) {
            File cand = new File(parent,
                    i == 0 ? base : base + "-" + i);
            if (cand.mkdir()) return cand;
        }
        return null;
    }

    static String escapeHashRel(String rel) {
        return rel.replace("\\", "\\\\").replace("\t", "\\t")
                .replace("\n", "\\n").replace("\r", "\\r");
    }

    static String unescapeHashRel(String rel) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < rel.length(); i++) {
            char c = rel.charAt(i);
            if (c == '\\' && i + 1 < rel.length()) {
                char n = rel.charAt(++i);
                sb.append(n == 't' ? '\t' : n == 'n' ? '\n'
                        : n == 'r' ? '\r' : n);
            } else sb.append(c);
        }
        return sb.toString();
    }

    static java.util.List<File> wsDexFiles(String ws) {
        java.util.List<File> out = new ArrayList<File>();
        File dir = new File(ws);
        File[] fs = dir.listFiles();
        if (fs != null) {
            for (File f : fs)
                if (f.isFile() && f.getName().toLowerCase().endsWith(".dex"))
                    out.add(f);
            // multidex 数字序：classes.dex < classes2 < ... < classes10
            // （字典序会把 classes10 排到 classes2 前，索引 dex 序
            // 与 ART 加载序不一致，重复类判定会错位）
            java.util.Collections.sort(out,
                    new java.util.Comparator<File>() {
                public int compare(File a, File b) {
                    int na = dexOrdinal(a.getName());
                    int nb = dexOrdinal(b.getName());
                    if (na != nb) return na < nb ? -1 : 1;
                    return a.getName().compareTo(b.getName());
                }
            });
        }
        return out;
    }

    static int dexOrdinal(String name) {
        String lower = name.toLowerCase(java.util.Locale.US);
        if (lower.equals("classes.dex")) return 1;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("classes([0-9]+)\\.dex").matcher(lower);
        if (m.matches()) {
            try { return Integer.parseInt(m.group(1)); }
            catch (NumberFormatException e) { return Integer.MAX_VALUE; }
        }
        return Integer.MAX_VALUE - 1;
    }

    static long dirSize(File d) {
        if (isSymlink(d)) return 0; // 不跟随，防成环
        if (d.isFile()) return d.length();
        long total = 0;
        java.util.ArrayDeque<File> stack =
                new java.util.ArrayDeque<File>();
        stack.push(d);
        long seen = 0;
        while (!stack.isEmpty()) {
            File cur = stack.pop();
            File[] fs = cur.listFiles();
            if (fs == null) continue;
            for (File f : fs) {
                if ((++seen & 0x3fff) == 0
                        && Thread.currentThread().isInterrupted())
                    return total;
                if (isSymlink(f)) continue;
                if (f.isDirectory()) stack.push(f);
                else total += f.length();
            }
        }
        return total;
    }

    /** v7.4.0 项目列表大小：排除 .snapshots/out/.sandbox/_splits
     *  大目录不全量递归，条目预算封顶，mtime 不变且 60 秒内复用缓存。
     *  size 为估算口径（调用方明示），不冒充全量精确大小。 */
    static final class SizeResult {
        public long size; public boolean cached; public boolean truncated;
    }
    private static final java.util.Map<String, long[]> SIZE_CACHE =
            new java.util.concurrent.ConcurrentHashMap<String, long[]>();
    static SizeResult dirSizeApprox(File d) {
        SizeResult r = new SizeResult();
        if (d == null || isSymlink(d) || !d.isDirectory()) return r;
        String key = d.getAbsolutePath();
        long mtime = d.lastModified();
        long now = System.currentTimeMillis();
        long[] hit = SIZE_CACHE.get(key);
        if (hit != null && hit[1] == mtime && now - hit[2] < 60000L) {
            r.size = hit[0]; r.cached = true; r.truncated = hit[3] != 0;
            return r;
        }
        long total = 0; long seen = 0;
        java.util.ArrayDeque<File> stack =
                new java.util.ArrayDeque<File>();
        stack.push(d);
        while (!stack.isEmpty()) {
            File cur = stack.pop();
            File[] fs = cur.listFiles();
            if (fs == null) continue;
            for (File f : fs) {
                if (++seen > 20000L) { r.truncated = true; break; }
                if ((seen & 0x3fff) == 0
                        && Thread.currentThread().isInterrupted()) {
                    r.truncated = true; break;
                }
                if (isSymlink(f)) continue;
                String n = f.getName();
                if (f.isDirectory()) {
                    if (n.equals(".snapshots") || n.equals("out")
                            || n.equals(".sandbox")
                            || n.equals("_splits")) continue;
                    stack.push(f);
                } else total += f.length();
            }
            if (r.truncated) break;
        }
        r.size = total;
        SIZE_CACHE.put(key, new long[]{total, mtime, now,
                r.truncated ? 1 : 0});
        return r;
    }
    static void clearSizeCacheForTest() { SIZE_CACHE.clear(); }

    static int densitySize(String dirName) {
        if (dirName.contains("mdpi")) return 48;
        if (dirName.contains("hdpi") && !dirName.contains("xhdpi")) return 72;
        if (dirName.contains("xhdpi") && !dirName.contains("xxhdpi")) return 96;
        if (dirName.contains("xxhdpi") && !dirName.contains("xxxhdpi")) return 144;
        if (dirName.contains("xxxhdpi")) return 192;
        return 192;
    }

    static String packerForEntry(String ln) {
        String base = ln.substring(ln.lastIndexOf('/') + 1);
        boolean so = base.endsWith(".so");
        if (so && (base.startsWith("libjiagu") || base.equals("libjiagu.so")))
            return "360加固";
        if (ln.contains("/.jiagu/") || base.equals(".jiagu")) return "360加固";
        if (so && (base.startsWith("libdexhelper") || base.startsWith("libsecexe")
                || base.startsWith("libsecmain"))) return "梆梆/爱加密加固";
        if (so && (base.startsWith("libshella") || base.equals("libshell.so")))
            return "腾讯乐固加固";
        if (so && base.startsWith("libprotectclass")) return "360加固";
        if (so && (base.startsWith("libchaosvmp") || base.startsWith("libvmprotect")))
            return "VMP 加固";
        if (so && base.startsWith("libnesec")) return "网易易盾加固";
        if (so && base.startsWith("libbaiduprotect")) return "百度加固";
        if (so && (base.startsWith("libsgmain") || base.startsWith("libsgsecurity")))
            return "阿里聚安全加固";
        if (so && base.startsWith("libddog")) return "娜迦加固";
        if (so && base.startsWith("libpairipcore")) return "Google PairIP";
        if (so && base.startsWith("libdexguard")) return "DexGuard";
        return null;
    }

    static boolean isRefString(String s) {
        return s != null && s.matches("@[0-9a-fA-F]{8}");
    }

    static boolean versionNameIsRef(Axml.Info in) {
        return in.versionNameIsRef || isRefString(in.versionName);
    }

    static String truncStr(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max)
                + "\n…(已截断，共 " + s.length() + " 字)";
    }

    static String jsonString(String s) {
        return "\"" + (s == null ? "" : s.replace("\\", "\\\\")
                .replace("\"", "\\\"").replace("\n", "\\n")) + "\"";
    }

    static String joinLines(java.util.List<String> l) {
        StringBuilder sb = new StringBuilder();
        for (String x : l) sb.append(x).append('\n');
        return sb.toString();
    }

    static boolean isBenignDexMiss(String err) {
        if (err == null) return false;
        return err.contains("method not found")
                || err.contains("class not defined in dex")
                || err.contains("method referenced-only");
    }

    static String sha256(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        FileInputStream in = new FileInputStream(f);
        try {
            byte[] buf = new byte[65536]; int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        } finally {
            try { in.close(); } catch (Exception ignored) {}
        }
        StringBuilder hex = new StringBuilder();
        for (byte b : md.digest()) hex.append(String.format("%02x", b));
        return hex.toString();
    }

    /** 严格 UTF-8 解码：含非法字节返回 null。宽松解码会把 GBK 等字节换成
     *  U+FFFD，改后写回就毁掉整份文件，凡「读文本→改→写回」必须用它。 */
    static String decodeUtf8Strict(byte[] raw) {
        try {
            return java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(
                            java.nio.charset.CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(raw)).toString();
        } catch (java.nio.charset.CharacterCodingException e) {
            return null;
        }
    }

    static boolean lexists(File f) {
        return f.exists() || java.nio.file.Files.isSymbolicLink(f.toPath());
    }

    static boolean isSymlink(File f) {
        return java.nio.file.Files.isSymbolicLink(f.toPath());
    }}
