package com.lvmancang.apkaistudio;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * ProjectOps：项目级纯逻辑工具（无 Android 依赖，可桌面单测）。
 *
 * <p>包含五块能力，全部只做“分析 / 生成 / 格式化”，不执行 root 命令、
 * 不删除文件、不安装 APK：</p>
 * <ol>
 *   <li>APK 对比 {@link #compareApk(File, File)}：zip 条目增删改
 *       （大小 + CRC + SHA-256）、dex、so ABI、META-INF 签名文件、总体积。
 *       Manifest / 类 / 资源差异本模块不解析，只合并调用方传入的
 *       {@link ParsedSummary}；没传就不编造，报告里明确标注未提供。</li>
 *   <li>工作区统计 {@link #workspaceStats(File)}：总大小、文件数、
 *       各一级子目录占用、最大文件、清理候选（只列出，绝不删除）。</li>
 *   <li>构建历史 {@link BuildRecord}：手写 JSON 序列化 / 反序列化，
 *       以 JSON Lines 追加与读取。</li>
 *   <li>测试脚本模型：行式 DSL 解析校验、生成 root shell 命令序列、
 *       执行结果报告格式。本模块不执行命令。</li>
 *   <li>崩溃日志分析 {@link #analyzeLogcat(String, String)}：
 *       从 logcat 文本提取 FATAL EXCEPTION / ANR 并判断与目标包相关性。</li>
 * </ol>
 *
 * <p>兼容性：只用 Java 8 语言特性与老 API（java.io / java.util.zip），
 * 可直接进 Android 工程；桌面用 JDK 17 编译测试同样通过。</p>
 */
public final class ProjectOps {

    private ProjectOps() {}

    // =====================================================================
    // 通用小工具
    // =====================================================================

    /** 人类可读字节数，如 1.5 MB。负数原样以 B 显示。 */
    public static String humanBytes(long bytes) {
        if (bytes < 0) return bytes + " B";
        if (bytes < 1024) return bytes + " B";
        String[] units = {"KB", "MB", "GB", "TB"};
        double v = bytes;
        int i = -1;
        while (v >= 1024 && i < units.length - 1) { v /= 1024.0; i++; }
        return String.format(Locale.US, "%.1f %s", v, units[i]);
    }

    /** 带符号的人类可读差值，如 +1.5 MB / -3 KB / 0 B。 */
    public static String humanDelta(long delta) {
        if (delta == 0) return "0 B";
        return (delta > 0 ? "+" : "-") + humanBytes(Math.abs(delta));
    }

    /** 文件 SHA-256（小写 hex），流式读取。 */
    public static String sha256Hex(File f) throws IOException {
        MessageDigest md = newSha256();
        InputStream in = new FileInputStream(f);
        try {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        } finally {
            in.close();
        }
        return toHex(md.digest());
    }

    /** 字节数组 SHA-256（小写 hex）。 */
    public static String sha256Hex(byte[] data) {
        MessageDigest md = newSha256();
        md.update(data == null ? new byte[0] : data);
        return toHex(md.digest());
    }

    /** 是否为合法 SHA-256 hex（64 位十六进制，大小写均可）。 */
    public static boolean isValidSha256(String s) {
        if (s == null || s.length() != 64) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f')
                    || (c >= 'A' && c <= 'F');
            if (!ok) return false;
        }
        return true;
    }

    private static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static String toHex(byte[] data) {
        StringBuilder sb = new StringBuilder(data.length * 2);
        for (byte b : data) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    private static String nz(String s) { return s == null ? "" : s; }

    private static String readAllText(File f) throws IOException {
        StringBuilder sb = new StringBuilder();
        BufferedReader r = new BufferedReader(
                new InputStreamReader(new FileInputStream(f), "UTF-8"));
        try {
            char[] buf = new char[8192];
            int n;
            while ((n = r.read(buf)) > 0) sb.append(buf, 0, n);
        } finally {
            r.close();
        }
        return sb.toString();
    }

    // ---- 手写 JSON（仅够本模块用：字符串转义 + 扁平对象/数组解析） ----

    /** JSON 字符串转义（不含外层引号）。 */
    static String jsonEscape(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format(Locale.US, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.toString();
    }

    static String jsonStr(String s) { return "\"" + jsonEscape(s) + "\""; }

    private static String jsonStrArray(List<String> items) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(jsonStr(items.get(i)));
        }
        return sb.append(']').toString();
    }

    /**
     * 极简 JSON 解析器：支持对象 / 数组 / 字符串 / 数字 / true / false / null。
     * 对象解析为 LinkedHashMap&lt;String,Object&gt;，数组为 List&lt;Object&gt;，
     * 整数为 Long，小数为 Double。解析失败抛 IOException（带位置）。
     */
    static final class JsonParser {
        private final String s;
        private int pos;

        JsonParser(String s) { this.s = s == null ? "" : s; }

        Object parseValue() throws IOException {
            skipWs();
            if (pos >= s.length()) throw err("unexpected end");
            char c = s.charAt(pos);
            if (c == '{') return parseObject();
            if (c == '[') return parseArray();
            if (c == '"') return parseString();
            if (c == 't') { expect("true"); return Boolean.TRUE; }
            if (c == 'f') { expect("false"); return Boolean.FALSE; }
            if (c == 'n') { expect("null"); return null; }
            return parseNumber();
        }

        Map<String, Object> parseObject() throws IOException {
            LinkedHashMap<String, Object> map = new LinkedHashMap<String, Object>();
            expectChar('{');
            skipWs();
            if (peek('}')) { pos++; return map; }
            while (true) {
                skipWs();
                String key = parseString();
                skipWs();
                expectChar(':');
                Object val = parseValue();
                map.put(key, val);
                skipWs();
                if (peek(',')) { pos++; continue; }
                if (peek('}')) { pos++; return map; }
                throw err("expected ',' or '}' in object");
            }
        }

        List<Object> parseArray() throws IOException {
            ArrayList<Object> list = new ArrayList<Object>();
            expectChar('[');
            skipWs();
            if (peek(']')) { pos++; return list; }
            while (true) {
                list.add(parseValue());
                skipWs();
                if (peek(',')) { pos++; continue; }
                if (peek(']')) { pos++; return list; }
                throw err("expected ',' or ']' in array");
            }
        }

        String parseString() throws IOException {
            expectChar('"');
            StringBuilder sb = new StringBuilder();
            while (pos < s.length()) {
                char c = s.charAt(pos++);
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    if (pos >= s.length()) throw err("bad escape at end");
                    char e = s.charAt(pos++);
                    switch (e) {
                        case '"': sb.append('"'); break;
                        case '\\': sb.append('\\'); break;
                        case '/': sb.append('/'); break;
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'u':
                            if (pos + 4 > s.length()) throw err("bad \\u escape");
                            String hex = s.substring(pos, pos + 4);
                            pos += 4;
                            try {
                                sb.append((char) Integer.parseInt(hex, 16));
                            } catch (NumberFormatException nfe) {
                                throw err("bad \\u escape: " + hex);
                            }
                            break;
                        default: throw err("bad escape: \\" + e);
                    }
                } else {
                    sb.append(c);
                }
            }
            throw err("unterminated string");
        }

        private Object parseNumber() throws IOException {
            int start = pos;
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if ((c >= '0' && c <= '9') || c == '-' || c == '+'
                        || c == '.' || c == 'e' || c == 'E') {
                    pos++;
                } else break;
            }
            if (start == pos) throw err("unexpected character '" + s.charAt(pos) + "'");
            String num = s.substring(start, pos);
            try {
                if (num.indexOf('.') >= 0 || num.indexOf('e') >= 0
                        || num.indexOf('E') >= 0) {
                    return Double.valueOf(num);
                }
                return Long.valueOf(num);
            } catch (NumberFormatException nfe) {
                throw err("bad number: " + num);
            }
        }

        private void expect(String lit) throws IOException {
            if (!s.regionMatches(pos, lit, 0, lit.length())) {
                throw err("expected " + lit);
            }
            pos += lit.length();
        }

        private void expectChar(char c) throws IOException {
            skipWs();
            if (pos >= s.length() || s.charAt(pos) != c) {
                throw err("expected '" + c + "'");
            }
            pos++;
        }

        private boolean peek(char c) {
            return pos < s.length() && s.charAt(pos) == c;
        }

        private void skipWs() {
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') pos++;
                else break;
            }
        }

        private IOException err(String msg) {
            return new IOException("JSON parse error at " + pos + ": " + msg);
        }
    }

    // =====================================================================
    // 1. APK 对比
    // =====================================================================

    /** zip 内单个条目。size 为解压后实际字节数，crc/sha256 为内容校验。 */
    public static final class EntryInfo {
        public final String name;
        public final long size;
        public final long compressedSize; // -1 表示 zip 头未给出
        public final long crc;            // 无符号 CRC32
        public final String sha256;

        EntryInfo(String name, long size, long compressedSize, long crc, String sha256) {
            this.name = name;
            this.size = size;
            this.compressedSize = compressedSize;
            this.crc = crc;
            this.sha256 = sha256;
        }
    }

    /** 同名条目在 A/B 间的变化。 */
    public static final class EntryChange {
        public final String name;
        public final EntryInfo oldEntry; // A
        public final EntryInfo newEntry; // B

        EntryChange(String name, EntryInfo oldEntry, EntryInfo newEntry) {
            this.name = name;
            this.oldEntry = oldEntry;
            this.newEntry = newEntry;
        }

        public long sizeDelta() { return newEntry.size - oldEntry.size; }
    }

    /**
     * 调用方已解析好的摘要（Manifest / 类 / 资源），本模块只做文本级合并对比，
     * 不自行解析 AndroidManifest.xml / dex 类表 / resources.arsc。
     * 任一字段为 null 表示调用方没提供该项，报告中标注“未提供”，不推测。
     * 摘要内容建议是一行一条的稳定文本（如 "package=com.x"、类名列表），
     * 相同则报“相同”，不同则原样并排展示 A/B。
     */
    public static final class ParsedSummary {
        public String manifest;
        public String classes;
        public String resources;

        public ParsedSummary() {}

        public ParsedSummary(String manifest, String classes, String resources) {
            this.manifest = manifest;
            this.classes = classes;
            this.resources = resources;
        }
    }

    /** 单个 APK（zip）的结构摘要。 */
    public static final class ApkInfo {
        public final File file;
        public final long totalBytes;                 // 文件本身大小
        public final Map<String, EntryInfo> entries;  // 按名排序，不含目录条目
        public final List<String> duplicateNames;     // 恒空：重复条目索引阶段已拒绝（P2-3 同口径），保留字段兼容旧调用方
        public final List<EntryInfo> dexFiles;        // classes.dex / classesN.dex
        public final long dexTotalBytes;
        public final List<String> soAbis;             // lib/<abi>/ 去重排序
        public final List<EntryInfo> soFiles;
        public final List<EntryInfo> signatureFiles;  // META-INF 下签名相关文件

        ApkInfo(File file, long totalBytes, Map<String, EntryInfo> entries,
                List<String> duplicateNames, List<EntryInfo> dexFiles,
                long dexTotalBytes, List<String> soAbis,
                List<EntryInfo> soFiles, List<EntryInfo> signatureFiles) {
            this.file = file;
            this.totalBytes = totalBytes;
            this.entries = entries;
            this.duplicateNames = duplicateNames;
            this.dexFiles = dexFiles;
            this.dexTotalBytes = dexTotalBytes;
            this.soAbis = soAbis;
            this.soFiles = soFiles;
            this.signatureFiles = signatureFiles;
        }

        public int entryCount() { return entries.size(); }
        public int dexCount() { return dexFiles.size(); }
    }

    /** APK 对比结果。added = B 有 A 无，removed = A 有 B 无。 */
    public static final class CompareResult {
        public final ApkInfo a;
        public final ApkInfo b;
        public final List<EntryInfo> added;
        public final List<EntryInfo> removed;
        public final List<EntryChange> changed;
        public final int unchangedCount;
        public final List<String> signatureAdded;
        public final List<String> signatureRemoved;
        public final List<String> signatureChanged;
        public final List<String> abiAdded;
        public final List<String> abiRemoved;
        /** 调用方摘要合并结果行；未提供摘要时为说明行，不含推测内容。 */
        public final List<String> parsedSummaryLines;
        public final boolean parsedSummaryProvided;

        CompareResult(ApkInfo a, ApkInfo b, List<EntryInfo> added,
                      List<EntryInfo> removed, List<EntryChange> changed,
                      int unchangedCount, List<String> signatureAdded,
                      List<String> signatureRemoved, List<String> signatureChanged,
                      List<String> abiAdded, List<String> abiRemoved,
                      List<String> parsedSummaryLines, boolean parsedSummaryProvided) {
            this.a = a;
            this.b = b;
            this.added = added;
            this.removed = removed;
            this.changed = changed;
            this.unchangedCount = unchangedCount;
            this.signatureAdded = signatureAdded;
            this.signatureRemoved = signatureRemoved;
            this.signatureChanged = signatureChanged;
            this.abiAdded = abiAdded;
            this.abiRemoved = abiRemoved;
            this.parsedSummaryLines = parsedSummaryLines;
            this.parsedSummaryProvided = parsedSummaryProvided;
        }

        public long totalDelta() { return b.totalBytes - a.totalBytes; }

        public boolean identicalEntries() {
            return added.isEmpty() && removed.isEmpty() && changed.isEmpty();
        }

        public String toText() {
            StringBuilder sb = new StringBuilder();
            sb.append("APK 对比\n");
            sb.append("A: ").append(a.file.getPath())
              .append(" (").append(humanBytes(a.totalBytes))
              .append(", ").append(a.entryCount()).append(" 条目)\n");
            sb.append("B: ").append(b.file.getPath())
              .append(" (").append(humanBytes(b.totalBytes))
              .append(", ").append(b.entryCount()).append(" 条目)\n");
            sb.append("总体积差: ").append(humanDelta(totalDelta()))
              .append(" (").append(totalDelta()).append(" B)\n");
            sb.append("条目: 新增 ").append(added.size())
              .append(" / 删除 ").append(removed.size())
              .append(" / 修改 ").append(changed.size())
              .append(" / 未变 ").append(unchangedCount).append('\n');
            appendEntryList(sb, "新增条目", added);
            appendEntryList(sb, "删除条目", removed);
            if (!changed.isEmpty()) {
                sb.append("修改条目:\n");
                for (EntryChange c : changed) {
                    sb.append("  ~ ").append(c.name)
                      .append("  ").append(humanBytes(c.oldEntry.size))
                      .append(" -> ").append(humanBytes(c.newEntry.size))
                      .append(" (").append(humanDelta(c.sizeDelta())).append(')')
                      .append("  crc ").append(Long.toHexString(c.oldEntry.crc))
                      .append(" -> ").append(Long.toHexString(c.newEntry.crc))
                      .append('\n');
                }
            }
            sb.append("dex: A ").append(a.dexCount()).append(" 个 / ")
              .append(humanBytes(a.dexTotalBytes))
              .append("，B ").append(b.dexCount()).append(" 个 / ")
              .append(humanBytes(b.dexTotalBytes)).append('\n');
            appendDex(sb, "A", a);
            appendDex(sb, "B", b);
            sb.append("so ABI: A ").append(a.soAbis)
              .append("，B ").append(b.soAbis);
            if (!abiAdded.isEmpty()) sb.append("，新增 ").append(abiAdded);
            if (!abiRemoved.isEmpty()) sb.append("，删除 ").append(abiRemoved);
            sb.append('\n');
            sb.append("签名文件(META-INF): A ").append(namesOf(a.signatureFiles))
              .append("，B ").append(namesOf(b.signatureFiles)).append('\n');
            if (!signatureAdded.isEmpty()) {
                sb.append("  签名新增: ").append(signatureAdded).append('\n');
            }
            if (!signatureRemoved.isEmpty()) {
                sb.append("  签名删除: ").append(signatureRemoved).append('\n');
            }
            if (!signatureChanged.isEmpty()) {
                sb.append("  签名内容变化: ").append(signatureChanged).append('\n');
            }
            // duplicateNames 恒空（重复条目 inspectApk 已拒绝），
            // 不再有"只比首个"的第二口径
            sb.append("Manifest/类/资源摘要:\n");
            for (String line : parsedSummaryLines) {
                sb.append("  ").append(line.replace("\n", "\n  ")).append('\n');
            }
            return sb.toString();
        }

        private static void appendEntryList(StringBuilder sb, String title,
                                            List<EntryInfo> list) {
            if (list.isEmpty()) return;
            sb.append(title).append(":\n");
            for (EntryInfo e : list) {
                sb.append("  ").append(title.startsWith("新增") ? "+ " : "- ")
                  .append(e.name).append("  ").append(humanBytes(e.size))
                  .append("  crc=").append(Long.toHexString(e.crc))
                  .append("  sha256=").append(e.sha256).append('\n');
            }
        }

        private static void appendDex(StringBuilder sb, String tag, ApkInfo info) {
            for (EntryInfo e : info.dexFiles) {
                sb.append("  dex[").append(tag).append("] ").append(e.name)
                  .append(' ').append(humanBytes(e.size)).append('\n');
            }
        }

        private static List<String> namesOf(List<EntryInfo> list) {
            ArrayList<String> names = new ArrayList<String>();
            for (EntryInfo e : list) names.add(e.name);
            return names;
        }

        public String toJson() {
            StringBuilder sb = new StringBuilder();
            sb.append('{');
            sb.append("\"a\":").append(apkInfoJson(a));
            sb.append(",\"b\":").append(apkInfoJson(b));
            sb.append(",\"totalDelta\":").append(totalDelta());
            sb.append(",\"added\":").append(entryArrayJson(added));
            sb.append(",\"removed\":").append(entryArrayJson(removed));
            sb.append(",\"changed\":[");
            for (int i = 0; i < changed.size(); i++) {
                EntryChange c = changed.get(i);
                if (i > 0) sb.append(',');
                sb.append("{\"name\":").append(jsonStr(c.name))
                  .append(",\"oldSize\":").append(c.oldEntry.size)
                  .append(",\"newSize\":").append(c.newEntry.size)
                  .append(",\"sizeDelta\":").append(c.sizeDelta())
                  .append(",\"oldCrc\":").append(c.oldEntry.crc)
                  .append(",\"newCrc\":").append(c.newEntry.crc)
                  .append(",\"oldSha256\":").append(jsonStr(c.oldEntry.sha256))
                  .append(",\"newSha256\":").append(jsonStr(c.newEntry.sha256))
                  .append('}');
            }
            sb.append(']');
            sb.append(",\"unchangedCount\":").append(unchangedCount);
            sb.append(",\"signatureAdded\":").append(jsonStrArray(signatureAdded));
            sb.append(",\"signatureRemoved\":").append(jsonStrArray(signatureRemoved));
            sb.append(",\"signatureChanged\":").append(jsonStrArray(signatureChanged));
            sb.append(",\"abiAdded\":").append(jsonStrArray(abiAdded));
            sb.append(",\"abiRemoved\":").append(jsonStrArray(abiRemoved));
            sb.append(",\"parsedSummaryProvided\":").append(parsedSummaryProvided);
            sb.append(",\"parsedSummaryLines\":").append(jsonStrArray(parsedSummaryLines));
            sb.append('}');
            return sb.toString();
        }

        private static String apkInfoJson(ApkInfo info) {
            StringBuilder sb = new StringBuilder();
            sb.append("{\"path\":").append(jsonStr(info.file.getPath()));
            sb.append(",\"totalBytes\":").append(info.totalBytes);
            sb.append(",\"entryCount\":").append(info.entryCount());
            sb.append(",\"dexCount\":").append(info.dexCount());
            sb.append(",\"dexTotalBytes\":").append(info.dexTotalBytes);
            sb.append(",\"dex\":").append(entryArrayJson(info.dexFiles));
            sb.append(",\"soAbis\":").append(jsonStrArray(info.soAbis));
            sb.append(",\"soFiles\":").append(entryArrayJson(info.soFiles));
            sb.append(",\"signatureFiles\":")
              .append(entryArrayJson(info.signatureFiles));
            sb.append(",\"duplicateNames\":")
              .append(jsonStrArray(info.duplicateNames));
            sb.append('}');
            return sb.toString();
        }

        private static String entryArrayJson(List<EntryInfo> list) {
            StringBuilder sb = new StringBuilder("[");
            for (int i = 0; i < list.size(); i++) {
                EntryInfo e = list.get(i);
                if (i > 0) sb.append(',');
                sb.append("{\"name\":").append(jsonStr(e.name))
                  .append(",\"size\":").append(e.size)
                  .append(",\"compressedSize\":").append(e.compressedSize)
                  .append(",\"crc\":").append(e.crc)
                  .append(",\"sha256\":").append(jsonStr(e.sha256))
                  .append('}');
            }
            return sb.append(']').toString();
        }
    }

    /**
     * 读取单个 APK 的 zip 结构。每个条目流式算 SHA-256 与实际大小，
     * 大包会逐条目读一遍内容（这是 hash 对比的固有成本）。
     *
     * @throws IOException 文件不存在 / 不是 zip / 条目读取失败
     */
    public static ApkInfo inspectApk(File apk) throws IOException {
        if (apk == null || !apk.isFile()) {
            throw new IOException("APK 文件不存在: " + apk);
        }
        TreeMap<String, EntryInfo> entries = new TreeMap<String, EntryInfo>();
        ArrayList<String> duplicates = new ArrayList<String>();
        ZipFile zip;
        try {
            zip = new ZipFile(apk);
        } catch (IOException e) {
            throw new IOException("不是可读 zip/APK: " + apk.getPath()
                    + " (" + e.getMessage() + ")", e);
        }
        try {
            Enumeration<? extends ZipEntry> en = zip.entries();
            byte[] buf = new byte[65536];
            // 索引闸门：条目数/单条目/解压总量/压缩比（与解包同阈值），
            // 超限明示已扫描条目数并中断，不无限枚举/哈希异常膨胀包。
            ZipGuard.Budget budget = new ZipGuard.Budget();
            java.util.Set<String> seen = new java.util.HashSet<String>();
            while (en.hasMoreElements()) {
                ZipEntry ze = en.nextElement();
                // 重复条目与解包/校验同口径明确拒绝（P2-3），
                // 不再保留首条记 duplicates 让分析阶段看起来正常
                ZipGuard.checkNoDuplicate(seen, ze.getName());
                budget.checkDeclared(ze.getName(),
                        ze.isDirectory() ? 0 : ze.getSize(),
                        ze.getCompressedSize());
                if (ze.isDirectory()) continue;
                String name = ze.getName();
                MessageDigest md = newSha256();
                CRC32 crc = new CRC32();
                long size = 0;
                budget.beginActual(ze.getCompressedSize());
                InputStream in = zip.getInputStream(ze);
                if (in == null) {
                    throw new IOException("zip 条目不可读: " + name);
                }
                try {
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        budget.addBytes(name, n);
                        md.update(buf, 0, n);
                        crc.update(buf, 0, n);
                        size += n;
                    }
                } finally {
                    in.close();
                }
                EntryInfo info = new EntryInfo(name, size,
                        ze.getCompressedSize(), crc.getValue(),
                        toHex(md.digest()));
                entries.put(name, info);
            }
        } finally {
            zip.close();
        }

        // v5.6.0 StabilityGuard 接入：空归档不报正常对比
        java.util.List<long[]> sizes = new java.util.ArrayList<long[]>();
        for (EntryInfo e : entries.values())
            sizes.add(new long[]{e.size, e.compressedSize});
        StabilityGuard.ArchiveVerdict verdict =
                StabilityGuard.checkArchive(sizes);
        if (!verdict.ok)
            throw new IOException("归档预检拒绝：" + verdict.reason);
        ArrayList<EntryInfo> dex = new ArrayList<EntryInfo>();
        ArrayList<EntryInfo> so = new ArrayList<EntryInfo>();
        ArrayList<EntryInfo> sig = new ArrayList<EntryInfo>();
        TreeSet<String> abis = new TreeSet<String>();
        long dexTotal = 0;
        for (EntryInfo e : entries.values()) {
            if (isDexName(e.name)) { dex.add(e); dexTotal += e.size; }
            String abi = soAbiOf(e.name);
            if (abi != null) { so.add(e); abis.add(abi); }
            if (isSignatureName(e.name)) sig.add(e);
        }
        return new ApkInfo(apk, apk.length(), entries, duplicates, dex,
                dexTotal, new ArrayList<String>(abis), so, sig);
    }

    /** classes.dex / classes2.dex ...（仅根目录）。 */
    static boolean isDexName(String name) {
        if (name == null || name.indexOf('/') >= 0) return false;
        if (!name.startsWith("classes") || !name.endsWith(".dex")) return false;
        String mid = name.substring("classes".length(), name.length() - 4);
        if (mid.length() == 0) return true;
        for (int i = 0; i < mid.length(); i++) {
            if (!Character.isDigit(mid.charAt(i))) return false;
        }
        return true;
    }

    /** lib/&lt;abi&gt;/xxx.so 返回 abi，否则 null。 */
    static String soAbiOf(String name) {
        if (name == null || !name.startsWith("lib/") || !name.endsWith(".so")) {
            return null;
        }
        String rest = name.substring(4);
        int slash = rest.indexOf('/');
        if (slash <= 0 || slash == rest.length() - 1) return null;
        return rest.substring(0, slash);
    }

    /** META-INF 下签名相关文件：MANIFEST.MF / *.SF / *.RSA / *.DSA / *.EC。 */
    static boolean isSignatureName(String name) {
        if (name == null || !name.startsWith("META-INF/")) return false;
        String rest = name.substring("META-INF/".length());
        if (rest.indexOf('/') >= 0) return false;
        String up = rest.toUpperCase(Locale.US);
        return up.equals("MANIFEST.MF") || up.endsWith(".SF")
                || up.endsWith(".RSA") || up.endsWith(".DSA")
                || up.endsWith(".EC");
    }

    /** 对比两个 APK（不带已解析摘要）。 */
    public static CompareResult compareApk(File a, File b) throws IOException {
        return compareApk(a, b, null, null);
    }

    /**
     * 对比两个 APK，可选合并调用方已解析摘要。
     * summaryA/summaryB 任一为 null 或字段为 null 时，该项标注未提供，不推测。
     */
    public static CompareResult compareApk(File a, File b,
                                           ParsedSummary summaryA,
                                           ParsedSummary summaryB)
            throws IOException {
        ApkInfo ia = inspectApk(a);
        ApkInfo ib = inspectApk(b);

        ArrayList<EntryInfo> added = new ArrayList<EntryInfo>();
        ArrayList<EntryInfo> removed = new ArrayList<EntryInfo>();
        ArrayList<EntryChange> changed = new ArrayList<EntryChange>();
        int unchanged = 0;
        for (EntryInfo eb : ib.entries.values()) {
            EntryInfo ea = ia.entries.get(eb.name);
            if (ea == null) added.add(eb);
            else if (ea.size != eb.size || ea.crc != eb.crc
                    || !ea.sha256.equals(eb.sha256)) {
                changed.add(new EntryChange(eb.name, ea, eb));
            } else unchanged++;
        }
        for (EntryInfo ea : ia.entries.values()) {
            if (!ib.entries.containsKey(ea.name)) removed.add(ea);
        }

        ArrayList<String> sigAdded = new ArrayList<String>();
        ArrayList<String> sigRemoved = new ArrayList<String>();
        ArrayList<String> sigChanged = new ArrayList<String>();
        for (EntryInfo e : added) if (isSignatureName(e.name)) sigAdded.add(e.name);
        for (EntryInfo e : removed) if (isSignatureName(e.name)) sigRemoved.add(e.name);
        for (EntryChange c : changed) {
            if (isSignatureName(c.name)) sigChanged.add(c.name);
        }

        ArrayList<String> abiAdded = new ArrayList<String>(ib.soAbis);
        abiAdded.removeAll(ia.soAbis);
        ArrayList<String> abiRemoved = new ArrayList<String>(ia.soAbis);
        abiRemoved.removeAll(ib.soAbis);

        ArrayList<String> summaryLines = new ArrayList<String>();
        boolean provided = summaryA != null && summaryB != null;
        if (!provided) {
            summaryLines.add("未提供已解析摘要，未做 Manifest/类/资源差异"
                    + "（本模块不解析 AXML/dex 类表/arsc）");
        } else {
            appendSummaryDiff(summaryLines, "Manifest",
                    summaryA.manifest, summaryB.manifest);
            appendSummaryDiff(summaryLines, "类",
                    summaryA.classes, summaryB.classes);
            appendSummaryDiff(summaryLines, "资源",
                    summaryA.resources, summaryB.resources);
        }

        return new CompareResult(ia, ib, added, removed, changed, unchanged,
                sigAdded, sigRemoved, sigChanged, abiAdded, abiRemoved,
                summaryLines, provided);
    }

    private static void appendSummaryDiff(List<String> lines, String label,
                                          String va, String vb) {
        if (va == null || vb == null) {
            lines.add(label + ": 未提供（A "
                    + (va == null ? "无" : "有") + " / B "
                    + (vb == null ? "无" : "有") + "），不推测差异");
        } else if (va.equals(vb)) {
            lines.add(label + ": 相同");
        } else {
            lines.add(label + ": 不同\nA: " + va + "\nB: " + vb);
        }
    }

    // =====================================================================
    // 2. 工作区统计
    // =====================================================================

    /** 一级子目录（或根目录文件聚合）占用。 */
    public static final class DirStat {
        public final String name;   // 一级子目录名；根文件聚合为 "(根目录文件)"
        public final long bytes;
        public final int fileCount;

        DirStat(String name, long bytes, int fileCount) {
            this.name = name;
            this.bytes = bytes;
            this.fileCount = fileCount;
        }
    }

    public static final class FileStat {
        public final String path;   // 相对工作区根的路径
        public final long bytes;

        FileStat(String path, long bytes) {
            this.path = path;
            this.bytes = bytes;
        }
    }

    /** 清理候选：只识别列出，本模块绝不删除。 */
    public static final class CleanupCandidate {
        public final String path;   // 相对工作区根的路径
        public final long bytes;
        public final int fileCount;
        public final String reason; // 如 "缓存目录" / "构建产物目录" / "临时文件"

        CleanupCandidate(String path, long bytes, int fileCount, String reason) {
            this.path = path;
            this.bytes = bytes;
            this.fileCount = fileCount;
            this.reason = reason;
        }
    }

    public static final class WorkspaceStats {
        public final File root;
        public final long totalBytes;
        public final int fileCount;
        public final int dirCount;
        /** 一级子目录占用，按大小降序；含 "(根目录文件)" 聚合（如有）。 */
        public final List<DirStat> topDirs;
        /** 最大文件（相对路径），按大小降序，至多 topN 个。 */
        public final List<FileStat> largestFiles;
        public final List<CleanupCandidate> cleanupCandidates;
        public final long cleanupBytes; // 候选合计（不重叠计数）
        /** 无法读取 / 超深跳过的路径说明。 */
        public final List<String> warnings;

        WorkspaceStats(File root, long totalBytes, int fileCount, int dirCount,
                       List<DirStat> topDirs, List<FileStat> largestFiles,
                       List<CleanupCandidate> cleanupCandidates,
                       long cleanupBytes, List<String> warnings) {
            this.root = root;
            this.totalBytes = totalBytes;
            this.fileCount = fileCount;
            this.dirCount = dirCount;
            this.topDirs = topDirs;
            this.largestFiles = largestFiles;
            this.cleanupCandidates = cleanupCandidates;
            this.cleanupBytes = cleanupBytes;
            this.warnings = warnings;
        }

        public String toText() {
            StringBuilder sb = new StringBuilder();
            sb.append("工作区统计: ").append(root.getPath()).append('\n');
            sb.append("总大小 ").append(humanBytes(totalBytes))
              .append(" (").append(totalBytes).append(" B)，文件 ")
              .append(fileCount).append(" 个，目录 ").append(dirCount)
              .append(" 个\n");
            sb.append("一级占用:\n");
            for (DirStat d : topDirs) {
                sb.append("  ").append(d.name).append("  ")
                  .append(humanBytes(d.bytes))
                  .append("  (").append(d.fileCount).append(" 文件)\n");
            }
            sb.append("最大文件:\n");
            for (FileStat f : largestFiles) {
                sb.append("  ").append(f.path).append("  ")
                  .append(humanBytes(f.bytes)).append('\n');
            }
            sb.append("清理候选（仅列出，未删除）合计 ")
              .append(humanBytes(cleanupBytes)).append(":\n");
            for (CleanupCandidate c : cleanupCandidates) {
                sb.append("  ").append(c.path).append("  ")
                  .append(humanBytes(c.bytes))
                  .append("  [").append(c.reason).append("]\n");
            }
            for (String w : warnings) sb.append("警告: ").append(w).append('\n');
            return sb.toString();
        }

        public String toJson() {
            StringBuilder sb = new StringBuilder();
            sb.append("{\"root\":").append(jsonStr(root.getPath()));
            sb.append(",\"totalBytes\":").append(totalBytes);
            sb.append(",\"fileCount\":").append(fileCount);
            sb.append(",\"dirCount\":").append(dirCount);
            sb.append(",\"topDirs\":[");
            for (int i = 0; i < topDirs.size(); i++) {
                DirStat d = topDirs.get(i);
                if (i > 0) sb.append(',');
                sb.append("{\"name\":").append(jsonStr(d.name))
                  .append(",\"bytes\":").append(d.bytes)
                  .append(",\"fileCount\":").append(d.fileCount).append('}');
            }
            sb.append("],\"largestFiles\":[");
            for (int i = 0; i < largestFiles.size(); i++) {
                FileStat f = largestFiles.get(i);
                if (i > 0) sb.append(',');
                sb.append("{\"path\":").append(jsonStr(f.path))
                  .append(",\"bytes\":").append(f.bytes).append('}');
            }
            sb.append("],\"cleanupCandidates\":[");
            for (int i = 0; i < cleanupCandidates.size(); i++) {
                CleanupCandidate c = cleanupCandidates.get(i);
                if (i > 0) sb.append(',');
                sb.append("{\"path\":").append(jsonStr(c.path))
                  .append(",\"bytes\":").append(c.bytes)
                  .append(",\"fileCount\":").append(c.fileCount)
                  .append(",\"reason\":").append(jsonStr(c.reason)).append('}');
            }
            sb.append("],\"cleanupBytes\":").append(cleanupBytes);
            sb.append(",\"warnings\":").append(jsonStrArray(warnings));
            sb.append('}');
            return sb.toString();
        }
    }

    /** 缓存目录名（小写匹配）。 */
    private static final String[] CACHE_DIR_NAMES = {
            "cache", "caches", ".cache", "code_cache", "no_backup_cache"
    };
    /** 构建产物 / 中间产物目录名（小写匹配）。 */
    private static final String[] BUILD_DIR_NAMES = {
            "build", ".gradle", "intermediates", "generated", ".cxx",
            "cmake-build-debug", "cmake-build-release", "obj", "bin"
    };
    /** 临时目录名（小写匹配）。 */
    private static final String[] TMP_DIR_NAMES = {
            "tmp", "temp", ".tmp"
    };

    private static String cleanupReasonForDir(String name) {
        String lower = name.toLowerCase(Locale.US);
        for (String n : CACHE_DIR_NAMES) if (n.equals(lower)) return "缓存目录";
        for (String n : BUILD_DIR_NAMES) if (n.equals(lower)) return "构建产物目录";
        for (String n : TMP_DIR_NAMES) if (n.equals(lower)) return "临时目录";
        return null;
    }

    private static String cleanupReasonForFile(String name) {
        String lower = name.toLowerCase(Locale.US);
        if (lower.endsWith(".tmp") || lower.endsWith(".temp")
                || lower.endsWith(".part")) {
            return "临时文件";
        }
        return null;
    }

    /** 工作区统计，最大文件取前 10。 */
    public static WorkspaceStats workspaceStats(File dir) throws IOException {
        return workspaceStats(dir, 10);
    }

    /**
     * 递归统计工作区。符号链接不跟随（按 0 字节文件计数并记警告），
     * 避免环路与重复计数；深度上限 64。清理候选只列出不删除：
     * 父目录已是候选时不再单独列其子目录，合计不重叠。
     */
    public static WorkspaceStats workspaceStats(File dir, int topN)
            throws IOException {
        if (dir == null || !dir.isDirectory()) {
            throw new IOException("工作区目录不存在: " + dir);
        }
        if (topN < 0) topN = 0;
        StatsAcc acc = new StatsAcc();
        // 一级子项分别统计，便于给出 topDirs
        ArrayList<DirStat> topDirs = new ArrayList<DirStat>();
        File[] children = dir.listFiles();
        if (children == null) {
            throw new IOException("工作区目录不可读: " + dir.getPath());
        }
        long rootFilesBytes = 0;
        int rootFilesCount = 0;
        for (File child : children) {
            if (isSymlink(child)) {
                acc.warnings.add("跳过符号链接: " + child.getName());
                acc.fileCount++;
                rootFilesCount++;
                continue;
            }
            if (child.isDirectory()) {
                long beforeBytes = acc.totalBytes;
                int beforeFiles = acc.fileCount;
                acc.dirCount++;
                String reason = cleanupReasonForDir(child.getName());
                walkDir(child, child.getName(), 1, reason != null, acc);
                long subBytes = acc.totalBytes - beforeBytes;
                int subFiles = acc.fileCount - beforeFiles;
                topDirs.add(new DirStat(child.getName(), subBytes, subFiles));
                if (reason != null) {
                    acc.candidates.add(new CleanupCandidate(
                            child.getName(), subBytes, subFiles, reason));
                }
            } else if (child.isFile()) {
                long len = child.length();
                acc.totalBytes += len;
                acc.fileCount++;
                rootFilesBytes += len;
                rootFilesCount++;
                acc.allFiles.add(new FileStat(child.getName(), len));
                String reason = cleanupReasonForFile(child.getName());
                if (reason != null) {
                    acc.candidates.add(new CleanupCandidate(
                            child.getName(), len, 1, reason));
                }
            }
        }
        if (rootFilesCount > 0) {
            topDirs.add(new DirStat("(根目录文件)", rootFilesBytes, rootFilesCount));
        }
        Collections.sort(topDirs, new Comparator<DirStat>() {
            public int compare(DirStat x, DirStat y) {
                return Long.compare(y.bytes, x.bytes);
            }
        });
        Collections.sort(acc.allFiles, new Comparator<FileStat>() {
            public int compare(FileStat x, FileStat y) {
                int c = Long.compare(y.bytes, x.bytes);
                return c != 0 ? c : x.path.compareTo(y.path);
            }
        });
        List<FileStat> largest = new ArrayList<FileStat>(
                acc.allFiles.subList(0, Math.min(topN, acc.allFiles.size())));
        Collections.sort(acc.candidates, new Comparator<CleanupCandidate>() {
            public int compare(CleanupCandidate x, CleanupCandidate y) {
                return Long.compare(y.bytes, x.bytes);
            }
        });
        long cleanupBytes = 0;
        for (CleanupCandidate c : acc.candidates) cleanupBytes += c.bytes;
        return new WorkspaceStats(dir, acc.totalBytes, acc.fileCount,
                acc.dirCount, topDirs, largest, acc.candidates,
                cleanupBytes, acc.warnings);
    }

    private static final class StatsAcc {
        long totalBytes;
        int fileCount;
        int dirCount;
        final ArrayList<FileStat> allFiles = new ArrayList<FileStat>();
        final ArrayList<CleanupCandidate> candidates =
                new ArrayList<CleanupCandidate>();
        final ArrayList<String> warnings = new ArrayList<String>();
    }

    private static void walkDir(File dir, String relPath, int depth,
                                boolean insideCandidate, StatsAcc acc) {
        if (depth > 64) {
            acc.warnings.add("目录过深跳过: " + relPath);
            return;
        }
        File[] children = dir.listFiles();
        if (children == null) {
            acc.warnings.add("目录不可读: " + relPath);
            return;
        }
        for (File child : children) {
            String rel = relPath + "/" + child.getName();
            if (isSymlink(child)) {
                acc.warnings.add("跳过符号链接: " + rel);
                acc.fileCount++;
                continue;
            }
            if (child.isDirectory()) {
                acc.dirCount++;
                String reason = insideCandidate
                        ? null : cleanupReasonForDir(child.getName());
                long beforeBytes = acc.totalBytes;
                int beforeFiles = acc.fileCount;
                walkDir(child, rel, depth + 1,
                        insideCandidate || reason != null, acc);
                if (reason != null) {
                    acc.candidates.add(new CleanupCandidate(rel,
                            acc.totalBytes - beforeBytes,
                            acc.fileCount - beforeFiles, reason));
                }
            } else if (child.isFile()) {
                long len = child.length();
                acc.totalBytes += len;
                acc.fileCount++;
                acc.allFiles.add(new FileStat(rel, len));
                if (!insideCandidate) {
                    String reason = cleanupReasonForFile(child.getName());
                    if (reason != null) {
                        acc.candidates.add(new CleanupCandidate(rel, len, 1, reason));
                    }
                }
            }
        }
    }

    /** 不依赖 java.nio 的符号链接判断：规范路径与绝对路径不一致视为链接。 */
    private static boolean isSymlink(File f) {
        try {
            File abs = f.getAbsoluteFile();
            File canon = f.getCanonicalFile();
            File absParent = abs.getParentFile();
            File canonParent = canon.getParentFile();
            if (absParent == null || canonParent == null) return false;
            // 父目录本身可能是链接（如 /data/user/0 -> /data/data），
            // 只比较“父目录规范化后 + 文件名”与自身规范路径。
            File expected = new File(canonParent, f.getName());
            return !expected.getPath().equals(canon.getPath());
        } catch (IOException e) {
            return false;
        }
    }

    // =====================================================================
    // 3. 构建历史模型
    // =====================================================================

    /**
     * 一条构建记录。signType 如 "v1" / "v2" / "v1+v2" / "debug" / "未签名"，
     * verifyLevel 为调用方的验证档位字符串（如 "未验证" / "已安装" / "已启动"），
     * 本模块只存取不判定。timeMillis 为构建完成时间（epoch 毫秒）。
     */
    public static final class BuildRecord {
        public long timeMillis;
        public String version;     // 应用版本，如 "3.3.0" 或 versionCode 文本
        public String artifact;    // 产物路径/文件名
        public long sizeBytes;
        public String sha256;
        public String signType;
        public String verifyLevel;
        public String note;

        public BuildRecord() {
            this.version = "";
            this.artifact = "";
            this.sha256 = "";
            this.signType = "";
            this.verifyLevel = "";
            this.note = "";
        }

        public BuildRecord(long timeMillis, String version, String artifact,
                           long sizeBytes, String sha256, String signType,
                           String verifyLevel, String note) {
            this.timeMillis = timeMillis;
            this.version = nz(version);
            this.artifact = nz(artifact);
            this.sizeBytes = sizeBytes;
            this.sha256 = nz(sha256);
            this.signType = nz(signType);
            this.verifyLevel = nz(verifyLevel);
            this.note = nz(note);
        }

        /** 由产物文件直接生成记录（自动填大小与 sha256）。 */
        public static BuildRecord ofArtifact(File artifact, String version,
                                             String signType, String verifyLevel,
                                             String note) throws IOException {
            if (artifact == null || !artifact.isFile()) {
                throw new IOException("产物文件不存在: " + artifact);
            }
            return new BuildRecord(System.currentTimeMillis(), version,
                    artifact.getPath(), artifact.length(),
                    sha256Hex(artifact), signType, verifyLevel, note);
        }

        /** 本地时间文本 yyyy-MM-dd HH:mm:ss。 */
        public String timeText() {
            return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                    .format(new Date(timeMillis));
        }

        /** 校验字段，返回问题列表（空 = 无问题）。不抛异常。 */
        public List<String> validate() {
            ArrayList<String> problems = new ArrayList<String>();
            if (timeMillis <= 0) problems.add("timeMillis 未设置");
            if (nz(artifact).length() == 0) problems.add("artifact 为空");
            if (sizeBytes < 0) problems.add("sizeBytes 为负数");
            if (nz(sha256).length() > 0 && !isValidSha256(sha256)) {
                problems.add("sha256 不是 64 位 hex");
            }
            return problems;
        }

        public String toJson() {
            StringBuilder sb = new StringBuilder();
            sb.append("{\"timeMillis\":").append(timeMillis);
            sb.append(",\"time\":").append(jsonStr(timeText()));
            sb.append(",\"version\":").append(jsonStr(version));
            sb.append(",\"artifact\":").append(jsonStr(artifact));
            sb.append(",\"sizeBytes\":").append(sizeBytes);
            sb.append(",\"sha256\":").append(jsonStr(sha256));
            sb.append(",\"signType\":").append(jsonStr(signType));
            sb.append(",\"verifyLevel\":").append(jsonStr(verifyLevel));
            sb.append(",\"note\":").append(jsonStr(note));
            sb.append('}');
            return sb.toString();
        }

        /** 从单个 JSON 对象解析；未知字段忽略，缺失字段取默认值。 */
        public static BuildRecord fromJson(String json) throws IOException {
            Object v = new JsonParser(json).parseValue();
            if (!(v instanceof Map)) {
                throw new IOException("BuildRecord JSON 不是对象");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> m = (Map<String, Object>) v;
            return fromMap(m);
        }

        static BuildRecord fromMap(Map<String, Object> m) {
            BuildRecord r = new BuildRecord();
            r.timeMillis = asLong(m.get("timeMillis"), 0);
            r.version = asString(m.get("version"));
            r.artifact = asString(m.get("artifact"));
            r.sizeBytes = asLong(m.get("sizeBytes"), 0);
            r.sha256 = asString(m.get("sha256"));
            r.signType = asString(m.get("signType"));
            r.verifyLevel = asString(m.get("verifyLevel"));
            r.note = asString(m.get("note"));
            return r;
        }

        private static String asString(Object o) {
            return o == null ? "" : String.valueOf(o);
        }

        private static long asLong(Object o, long def) {
            if (o instanceof Number) return ((Number) o).longValue();
            if (o instanceof String) {
                try { return Long.parseLong(((String) o).trim()); }
                catch (NumberFormatException e) { return def; }
            }
            return def;
        }

        public String toTextLine() {
            return timeText() + "  v" + nz(version) + "  " + nz(artifact)
                    + "  " + humanBytes(sizeBytes)
                    + "  签名=" + nz(signType)
                    + "  验证=" + nz(verifyLevel)
                    + (nz(note).length() > 0 ? "  备注=" + note : "");
        }
    }

    /** 记录列表 -> JSON 数组文本。 */
    public static String buildHistoryToJson(List<BuildRecord> records) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < records.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(records.get(i).toJson());
        }
        return sb.append(']').toString();
    }

    /** JSON 数组文本 -> 记录列表。 */
    public static List<BuildRecord> buildHistoryFromJson(String json)
            throws IOException {
        Object v = new JsonParser(json).parseValue();
        if (!(v instanceof List)) {
            throw new IOException("构建历史 JSON 不是数组");
        }
        ArrayList<BuildRecord> out = new ArrayList<BuildRecord>();
        for (Object item : (List<?>) v) {
            if (!(item instanceof Map)) {
                throw new IOException("构建历史条目不是对象: " + item);
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> m = (Map<String, Object>) item;
            out.add(BuildRecord.fromMap(m));
        }
        return out;
    }

    /**
     * 向历史文件追加一条记录（JSON Lines：一行一条，UTF-8）。
     * 父目录不存在时自动创建。并发追加需调用方加锁。
     */
    public static void appendBuildRecord(File historyFile, BuildRecord record)
            throws IOException {
        if (historyFile == null || record == null) {
            throw new IOException("historyFile/record 不能为 null");
        }
        File parent = historyFile.getAbsoluteFile().getParentFile();
        if (parent != null && !parent.isDirectory()) {
            if (!parent.mkdirs() && !parent.isDirectory()) {
                throw new IOException("无法创建目录: " + parent.getPath());
            }
        }
        Writer w = new OutputStreamWriter(
                new FileOutputStream(historyFile, true), "UTF-8");
        try {
            w.write(record.toJson());
            w.write('\n');
        } finally {
            w.close();
        }
    }

    /**
     * 读取构建历史。支持 JSON Lines（appendBuildRecord 写出的格式）
     * 与 JSON 数组两种文件内容。文件不存在返回空列表；
     * 某行损坏抛 IOException 并指出行号，不静默丢弃。
     */
    public static List<BuildRecord> readBuildHistory(File historyFile)
            throws IOException {
        ArrayList<BuildRecord> out = new ArrayList<BuildRecord>();
        if (historyFile == null || !historyFile.isFile()) return out;
        String text = readAllText(historyFile).trim();
        if (text.length() == 0) return out;
        if (text.startsWith("[")) return buildHistoryFromJson(text);
        String[] lines = text.split("\n");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.length() == 0) continue;
            try {
                out.add(BuildRecord.fromJson(line));
            } catch (IOException e) {
                throw new IOException("构建历史第 " + (i + 1)
                        + " 行损坏: " + e.getMessage(), e);
            }
        }
        return out;
    }

    // =====================================================================
    // 4. 测试脚本模型（只生成命令与报告，不执行）
    // =====================================================================

    /**
     * 行式测试脚本 DSL，一行一步，空行与以 # 开头的整行注释忽略
     * （不支持行尾注释，input/check 的文本里可含 #）：
     * <pre>
     * launch com.example.app                  按包名启动（monkey LAUNCHER）
     * launch com.example.app/.MainActivity    按组件启动（am start -W -n）
     * wait 2000 | wait 2000ms | wait 2s | wait 1.5s
     * tap 500 1200                            屏幕坐标像素
     * input hello world                       输入文本（空格转 %s；非 ASCII 有警告）
     * back                                    返回键
     * restart com.example.app                 force-stop 后重新启动
     * screenshot                              默认 /sdcard/apk_ai_test_shot_&lt;行号&gt;.png
     * screenshot /sdcard/shot1.png
     * check alive com.example.app             进程存活（pidof）
     * check foreground com.example.app        前台 Activity 属于该包
     * check text 欢迎使用                      UI 层级文本包含（uiautomator dump + grep -F）
     * check logcat FATAL EXCEPTION            logcat 包含文本（grep -F）
     * </pre>
     * check 也接受等号写法：check text=欢迎 / check alive=com.example.app。
     */
    public enum StepType {
        LAUNCH, WAIT, TAP, INPUT, BACK, RESTART, SCREENSHOT, CHECK
    }

    public static final class Step {
        public StepType type;
        public int lineNo;        // 脚本行号（1 起）；程序构造时可为 0
        public String raw = "";   // 原始行文本
        /** launch/restart 的包名或组件；check alive/foreground 的包名。 */
        public String target = "";
        public int x = -1;        // tap
        public int y = -1;        // tap
        public long millis;       // wait
        public String text = "";  // input 文本 / check text|logcat 的期望文本
        public String path = "";  // screenshot 路径
        public String checkKind = ""; // alive / foreground / text / logcat

        public Step() {}

        public Step(StepType type) { this.type = type; }

        /** 步骤的一行摘要，用于报告。 */
        public String describe() {
            if (type == null) return "(未知步骤)";
            switch (type) {
                case LAUNCH: return "launch " + target;
                case WAIT: return "wait " + millis + "ms";
                case TAP: return "tap " + x + " " + y;
                case INPUT: return "input " + text;
                case BACK: return "back";
                case RESTART: return "restart " + target;
                case SCREENSHOT: return "screenshot " + path;
                case CHECK:
                    return "check " + checkKind + " "
                            + ("alive".equals(checkKind)
                               || "foreground".equals(checkKind) ? target : text);
                default: return type.name();
            }
        }
    }

    public static final class ParseResult {
        public final List<Step> steps = new ArrayList<Step>();
        /** 致命问题（该行未生成步骤），含行号。 */
        public final List<String> errors = new ArrayList<String>();
        /** 非致命提醒（如 input 非 ASCII），步骤仍生成。 */
        public final List<String> warnings = new ArrayList<String>();

        public boolean ok() { return errors.isEmpty(); }
    }

    private static boolean isValidPackage(String pkg) {
        if (pkg == null) return false;
        // 至少两段，每段字母/下划线开头，后接字母数字下划线
        return pkg.matches("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+");
    }

    /** target 是否为合法包名或 包名/Activity 组件。 */
    private static boolean isValidTarget(String target) {
        if (target == null || target.length() == 0) return false;
        int slash = target.indexOf('/');
        if (slash < 0) return isValidPackage(target);
        String pkg = target.substring(0, slash);
        String act = target.substring(slash + 1);
        return isValidPackage(pkg)
                && act.matches("\\.?[A-Za-z_][A-Za-z0-9_.$]*");
    }

    private static String packageOf(String target) {
        int slash = nz(target).indexOf('/');
        return slash < 0 ? nz(target) : target.substring(0, slash);
    }

    /** 解析测试脚本。坏行记入 errors 并跳过，好行照常生成步骤。 */
    public static ParseResult parseScript(String script) {
        ParseResult result = new ParseResult();
        if (script == null) {
            result.errors.add("脚本为空(null)");
            return result;
        }
        String[] lines = script.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            int lineNo = i + 1;
            String line = lines[i].trim();
            if (line.length() == 0 || line.startsWith("#")) continue;
            int sp = indexOfWhitespace(line);
            String head = (sp < 0 ? line : line.substring(0, sp))
                    .toLowerCase(Locale.US);
            String rest = sp < 0 ? "" : line.substring(sp).trim();
            Step step = new Step();
            step.lineNo = lineNo;
            step.raw = line;
            String error = null;
            if ("launch".equals(head)) {
                step.type = StepType.LAUNCH;
                step.target = firstToken(rest);
                if (!isValidTarget(step.target)) {
                    error = "launch 需要合法包名或包名/Activity，实际: " + rest;
                } else if (hasExtraTokens(rest)) {
                    error = "launch 参数过多: " + rest;
                }
            } else if ("restart".equals(head)) {
                step.type = StepType.RESTART;
                step.target = firstToken(rest);
                if (!isValidTarget(step.target)) {
                    error = "restart 需要合法包名或包名/Activity，实际: " + rest;
                } else if (hasExtraTokens(rest)) {
                    error = "restart 参数过多: " + rest;
                }
            } else if ("wait".equals(head)) {
                step.type = StepType.WAIT;
                Long ms = parseWaitMillis(firstToken(rest));
                if (ms == null) {
                    error = "wait 需要时长如 2000 / 2000ms / 2s，实际: " + rest;
                } else if (ms.longValue() < 0 || ms.longValue() > 120000) {
                    error = "wait 时长超出 0..120000ms: " + rest;
                } else {
                    step.millis = ms.longValue();
                }
            } else if ("tap".equals(head)) {
                step.type = StepType.TAP;
                String[] parts = rest.split("\\s+");
                if (parts.length != 2) {
                    error = "tap 需要两个坐标 tap <x> <y>，实际: " + rest;
                } else {
                    try {
                        step.x = Integer.parseInt(parts[0]);
                        step.y = Integer.parseInt(parts[1]);
                        if (step.x < 0 || step.y < 0
                                || step.x > 20000 || step.y > 20000) {
                            error = "tap 坐标超出 0..20000: " + rest;
                        }
                    } catch (NumberFormatException e) {
                        error = "tap 坐标不是整数: " + rest;
                    }
                }
            } else if ("input".equals(head)) {
                step.type = StepType.INPUT;
                step.text = rest;
                if (rest.length() == 0) {
                    error = "input 需要文本";
                } else if (!isAscii(rest)) {
                    result.warnings.add("第 " + lineNo
                            + " 行: input 含非 ASCII，Android `input text`"
                            + " 通常无法输入中文等字符，命令仍已生成");
                }
            } else if ("back".equals(head)) {
                step.type = StepType.BACK;
                if (rest.length() > 0) error = "back 不需要参数: " + rest;
            } else if ("screenshot".equals(head)) {
                step.type = StepType.SCREENSHOT;
                step.path = rest.length() == 0
                        ? "/sdcard/apk_ai_test_shot_" + lineNo + ".png"
                        : firstToken(rest);
                if (!isValidScreenshotPath(step.path)) {
                    error = "screenshot 路径须为绝对路径且以 .png 结尾: " + rest;
                } else if (hasExtraTokens(rest)) {
                    error = "screenshot 参数过多: " + rest;
                }
            } else if ("check".equals(head)) {
                step.type = StepType.CHECK;
                error = parseCheck(step, rest);
            } else {
                error = "未知步骤: " + head
                        + "（支持 launch/wait/tap/input/back/restart/screenshot/check）";
            }
            if (error != null) {
                result.errors.add("第 " + lineNo + " 行: " + error);
            } else {
                result.steps.add(step);
            }
        }
        return result;
    }

    private static String parseCheck(Step step, String rest) {
        if (rest.length() == 0) {
            return "check 需要类型: alive/foreground/text/logcat";
        }
        String kind;
        String arg;
        int eq = rest.indexOf('=');
        int sp = indexOfWhitespace(rest);
        if (eq > 0 && (sp < 0 || eq < sp)) {
            kind = rest.substring(0, eq).trim().toLowerCase(Locale.US);
            arg = rest.substring(eq + 1).trim();
        } else if (sp > 0) {
            kind = rest.substring(0, sp).toLowerCase(Locale.US);
            arg = rest.substring(sp).trim();
        } else {
            return "check 缺少参数: " + rest;
        }
        step.checkKind = kind;
        if ("alive".equals(kind) || "foreground".equals(kind)) {
            step.target = firstToken(arg);
            if (!isValidPackage(step.target)) {
                return "check " + kind + " 需要合法包名，实际: " + arg;
            }
        } else if ("text".equals(kind) || "logcat".equals(kind)) {
            step.text = arg;
            if (arg.length() == 0) {
                return "check " + kind + " 需要期望文本";
            }
        } else {
            return "未知 check 类型: " + kind
                    + "（支持 alive/foreground/text/logcat）";
        }
        return null;
    }

    private static int indexOfWhitespace(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (Character.isWhitespace(s.charAt(i))) return i;
        }
        return -1;
    }

    private static String firstToken(String s) {
        String t = nz(s).trim();
        int sp = indexOfWhitespace(t);
        return sp < 0 ? t : t.substring(0, sp);
    }

    private static boolean hasExtraTokens(String s) {
        String t = nz(s).trim();
        return indexOfWhitespace(t) >= 0;
    }

    private static boolean isAscii(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) > 127) return false;
        }
        return true;
    }

    private static boolean isValidScreenshotPath(String path) {
        return path != null && path.startsWith("/")
                && path.toLowerCase(Locale.US).endsWith(".png")
                && path.indexOf(' ') < 0 && path.indexOf('\'') < 0
                && path.indexOf('"') < 0 && path.indexOf(';') < 0
                && path.indexOf('&') < 0 && path.indexOf('|') < 0
                && path.indexOf('$') < 0 && path.indexOf('`') < 0;
    }

    /** "2000" / "2000ms" / "2s" / "1.5s" -> 毫秒；非法返回 null。 */
    private static Long parseWaitMillis(String token) {
        if (token == null || token.length() == 0) return null;
        String t = token.toLowerCase(Locale.US);
        try {
            if (t.endsWith("ms")) {
                return Long.valueOf(Math.round(
                        Double.parseDouble(t.substring(0, t.length() - 2))));
            }
            if (t.endsWith("s")) {
                return Long.valueOf(Math.round(
                        Double.parseDouble(t.substring(0, t.length() - 1)) * 1000));
            }
            return Long.valueOf(Math.round(Double.parseDouble(t)));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * 校验程序构造的步骤列表，返回问题列表（空 = 可生成命令）。
     * parseScript 已做同等校验，此方法供直接构造 Step 的调用方使用。
     */
    public static List<String> validateSteps(List<Step> steps) {
        ArrayList<String> problems = new ArrayList<String>();
        if (steps == null || steps.isEmpty()) {
            problems.add("步骤列表为空");
            return problems;
        }
        for (int i = 0; i < steps.size(); i++) {
            Step s = steps.get(i);
            String at = "步骤 " + (i + 1)
                    + (s != null && s.lineNo > 0 ? "(第 " + s.lineNo + " 行)" : "")
                    + ": ";
            if (s == null || s.type == null) {
                problems.add(at + "步骤或类型为空");
                continue;
            }
            switch (s.type) {
                case LAUNCH:
                case RESTART:
                    if (!isValidTarget(s.target)) {
                        problems.add(at + "target 不是合法包名/组件: " + s.target);
                    }
                    break;
                case WAIT:
                    if (s.millis < 0 || s.millis > 120000) {
                        problems.add(at + "wait 超出 0..120000ms: " + s.millis);
                    }
                    break;
                case TAP:
                    if (s.x < 0 || s.y < 0 || s.x > 20000 || s.y > 20000) {
                        problems.add(at + "tap 坐标超出 0..20000: "
                                + s.x + "," + s.y);
                    }
                    break;
                case INPUT:
                    if (nz(s.text).length() == 0) problems.add(at + "input 文本为空");
                    break;
                case BACK:
                    break;
                case SCREENSHOT:
                    if (!isValidScreenshotPath(s.path)) {
                        problems.add(at + "screenshot 路径非法: " + s.path);
                    }
                    break;
                case CHECK:
                    if ("alive".equals(s.checkKind)
                            || "foreground".equals(s.checkKind)) {
                        if (!isValidPackage(s.target)) {
                            problems.add(at + "check " + s.checkKind
                                    + " 包名非法: " + s.target);
                        }
                    } else if ("text".equals(s.checkKind)
                            || "logcat".equals(s.checkKind)) {
                        if (nz(s.text).length() == 0) {
                            problems.add(at + "check " + s.checkKind + " 文本为空");
                        }
                    } else {
                        problems.add(at + "未知 check 类型: " + s.checkKind);
                    }
                    break;
                default:
                    problems.add(at + "未知步骤类型");
            }
        }
        return problems;
    }

    /** shell 单引号包裹，内部单引号按 '\'' 转义。 */
    public static String shellQuote(String s) {
        return "'" + nz(s).replace("'", "'\\''") + "'";
    }

    private static String launchCommand(String target) {
        if (nz(target).indexOf('/') >= 0) {
            return "am start -W -n " + shellQuote(target);
        }
        // 只有包名时用 monkey 拉起 LAUNCHER 入口，不猜 MainActivity 类名
        return "monkey -p " + shellQuote(target)
                + " -c android.intent.category.LAUNCHER 1";
    }

    private static String sleepCommand(long millis) {
        if (millis % 1000 == 0) return "sleep " + (millis / 1000);
        String sec = String.format(Locale.US, "%.3f", millis / 1000.0);
        while (sec.endsWith("0")) sec = sec.substring(0, sec.length() - 1);
        if (sec.endsWith(".")) sec = sec.substring(0, sec.length() - 1);
        return "sleep " + sec;
    }

    /**
     * 把步骤生成 root shell 命令序列，一步一条命令字符串
     * （复合步骤用 && / ; 拼在同一条里，便于与 StepResult 一一对应）。
     * 本模块只生成、不执行；执行方应逐条以 root shell 运行并收集
     * exitCode / 输出，再用 {@link TestReport} 格式化。
     *
     * <p>check 命令成功时输出含 CHECK_OK、失败含 CHECK_FAIL，
     * 用 {@link #evaluateStep(Step, int, String)} 判定。</p>
     */
    public static List<String> toShellCommands(List<Step> steps) {
        ArrayList<String> cmds = new ArrayList<String>();
        if (steps == null) return cmds;
        for (Step s : steps) cmds.add(toShellCommand(s));
        return cmds;
    }

    /** 单步 -> 一条 root shell 命令。 */
    public static String toShellCommand(Step s) {
        if (s == null || s.type == null) return "true # invalid step";
        switch (s.type) {
            case LAUNCH:
                return launchCommand(s.target);
            case WAIT:
                return sleepCommand(s.millis);
            case TAP:
                return "input tap " + s.x + " " + s.y;
            case INPUT: {
                // input text 用 %s 表示空格；其余字符原样（单引号包裹防 shell 展开）
                String encoded = nz(s.text).replace(" ", "%s");
                return "input text " + shellQuote(encoded);
            }
            case BACK:
                return "input keyevent 4";
            case RESTART:
                return "am force-stop " + shellQuote(packageOf(s.target))
                        + " && sleep 1 && " + launchCommand(s.target);
            case SCREENSHOT: {
                String path = nz(s.path);
                int slash = path.lastIndexOf('/');
                String parent = slash > 0 ? path.substring(0, slash) : "/";
                return "mkdir -p " + shellQuote(parent)
                        + " && screencap -p " + shellQuote(path);
            }
            case CHECK:
                return checkCommand(s);
            default:
                return "true # unknown step";
        }
    }

    private static String checkCommand(Step s) {
        String kind = nz(s.checkKind);
        if ("alive".equals(kind)) {
            return "pidof " + shellQuote(s.target)
                    + " >/dev/null 2>&1 && echo CHECK_OK alive " + s.target
                    + " || echo CHECK_FAIL alive " + s.target;
        }
        if ("foreground".equals(kind)) {
            return "dumpsys activity activities 2>/dev/null"
                    + " | grep -m 1 -E 'topResumedActivity|ResumedActivity'"
                    + " | grep -F -q -- " + shellQuote(s.target)
                    + " && echo CHECK_OK foreground " + s.target
                    + " || echo CHECK_FAIL foreground " + s.target;
        }
        if ("text".equals(kind)) {
            return "uiautomator dump /sdcard/apk_ai_window_dump.xml"
                    + " >/dev/null 2>&1; grep -F -q -- "
                    + shellQuote(s.text) + " /sdcard/apk_ai_window_dump.xml"
                    + " && echo CHECK_OK text"
                    + " || echo CHECK_FAIL text";
        }
        if ("logcat".equals(kind)) {
            return "logcat -d 2>/dev/null | grep -F -q -- "
                    + shellQuote(s.text)
                    + " && echo CHECK_OK logcat"
                    + " || echo CHECK_FAIL logcat";
        }
        return "echo CHECK_FAIL unknown-check-kind";
    }

    /**
     * 根据执行方回传的 exitCode / 输出判定一步是否通过：
     * check 步看 CHECK_OK 标记（命令本身 echo 后 exit 恒为 0，不能只看 exit），
     * 其余步看 exitCode == 0。
     */
    public static boolean evaluateStep(Step step, int exitCode, String output) {
        if (step != null && step.type == StepType.CHECK) {
            return output != null && output.contains("CHECK_OK")
                    && !output.contains("CHECK_FAIL");
        }
        return exitCode == 0;
    }

    /** 一步的执行结果（由执行方填充，本模块只格式化）。 */
    public static final class StepResult {
        public int index;          // 1 起
        public Step step;
        public String command = "";
        public int exitCode;
        public String output = "";
        public long durationMs;
        public boolean ok;

        public StepResult() {}

        public StepResult(int index, Step step, String command,
                          int exitCode, String output, long durationMs) {
            this.index = index;
            this.step = step;
            this.command = nz(command);
            this.exitCode = exitCode;
            this.output = nz(output);
            this.durationMs = durationMs;
            this.ok = evaluateStep(step, exitCode, output);
        }
    }

    /** 测试执行报告：汇总 + 文本 / JSON 两种格式。 */
    public static final class TestReport {
        public String name = "";
        public long startedAtMillis;
        public final List<StepResult> results = new ArrayList<StepResult>();

        public TestReport() {}

        public TestReport(String name, long startedAtMillis,
                          List<StepResult> results) {
            this.name = nz(name);
            this.startedAtMillis = startedAtMillis;
            if (results != null) this.results.addAll(results);
        }

        public int passed() {
            int n = 0;
            for (StepResult r : results) if (r.ok) n++;
            return n;
        }

        public int failed() { return results.size() - passed(); }

        public boolean allPassed() {
            return !results.isEmpty() && failed() == 0;
        }

        public String toText() {
            StringBuilder sb = new StringBuilder();
            sb.append("测试报告");
            if (name.length() > 0) sb.append(": ").append(name);
            sb.append('\n');
            if (startedAtMillis > 0) {
                sb.append("开始: ").append(new SimpleDateFormat(
                        "yyyy-MM-dd HH:mm:ss", Locale.US)
                        .format(new Date(startedAtMillis))).append('\n');
            }
            sb.append("结果: ").append(passed()).append(" 通过 / ")
              .append(failed()).append(" 失败 / 共 ")
              .append(results.size()).append(" 步")
              .append(allPassed() ? "（全部通过）" : "").append('\n');
            for (StepResult r : results) {
                sb.append(r.ok ? "[OK]   " : "[FAIL] ")
                  .append('#').append(r.index).append(' ')
                  .append(r.step == null ? "(未知步骤)" : r.step.describe())
                  .append("  exit=").append(r.exitCode)
                  .append("  ").append(r.durationMs).append("ms\n");
                sb.append("       $ ").append(r.command).append('\n');
                String out = nz(r.output).trim();
                if (out.length() > 0) {
                    sb.append("       ").append(out.replace("\n", "\n       "))
                      .append('\n');
                }
            }
            return sb.toString();
        }

        public String toJson() {
            StringBuilder sb = new StringBuilder();
            sb.append("{\"name\":").append(jsonStr(name));
            sb.append(",\"startedAtMillis\":").append(startedAtMillis);
            sb.append(",\"passed\":").append(passed());
            sb.append(",\"failed\":").append(failed());
            sb.append(",\"allPassed\":").append(allPassed());
            sb.append(",\"results\":[");
            for (int i = 0; i < results.size(); i++) {
                StepResult r = results.get(i);
                if (i > 0) sb.append(',');
                sb.append("{\"index\":").append(r.index);
                sb.append(",\"step\":").append(jsonStr(
                        r.step == null ? "" : r.step.describe()));
                sb.append(",\"command\":").append(jsonStr(r.command));
                sb.append(",\"exitCode\":").append(r.exitCode);
                sb.append(",\"output\":").append(jsonStr(r.output));
                sb.append(",\"durationMs\":").append(r.durationMs);
                sb.append(",\"ok\":").append(r.ok);
                sb.append('}');
            }
            sb.append("]}");
            return sb.toString();
        }
    }

    // =====================================================================
    // 5. 崩溃日志分析
    // =====================================================================

    /** 一次崩溃 / ANR 事件。 */
    public static final class Incident {
        public String type = "";           // FATAL / ANR
        public String packageName = "";    // 进程所属包（取不到为空）
        public String processName = "";    // Process: 行原文（如 com.x:remote）
        public int pid = -1;
        public String thread = "";         // FATAL EXCEPTION: <thread>
        public String exceptionClass = ""; // 如 java.lang.NullPointerException
        public String message = "";        // 异常消息 / ANR Reason
        public String causedBy = "";       // 最内层 Caused by 的异常类（无则空）
        /** 堆栈顶帧，至多 5 条，如 com.x.Main.onCreate(Main.java:10)。 */
        public final List<String> topFrames = new ArrayList<String>();
        /** 与目标包相关（包名相等/子进程，或堆栈帧在目标包内）。 */
        public boolean related;
        public int lineNo;                 // 在原文本中的起始行（1 起）

        public String toText() {
            StringBuilder sb = new StringBuilder();
            sb.append('[').append(type).append("] ")
              .append(packageName.length() > 0 ? packageName : "(包名未知)");
            if (pid > 0) sb.append(" pid=").append(pid);
            if (thread.length() > 0) sb.append(" thread=").append(thread);
            sb.append(related ? "  [与目标包相关]" : "  [与目标包无关/未知]");
            sb.append("  (logcat 第 ").append(lineNo).append(" 行)\n");
            if (exceptionClass.length() > 0) {
                sb.append("  异常: ").append(exceptionClass);
                if (message.length() > 0) sb.append(": ").append(message);
                sb.append('\n');
            } else if (message.length() > 0) {
                sb.append("  原因: ").append(message).append('\n');
            }
            if (causedBy.length() > 0) {
                sb.append("  Caused by: ").append(causedBy).append('\n');
            }
            for (String frame : topFrames) {
                sb.append("    at ").append(frame).append('\n');
            }
            return sb.toString();
        }

        String toJson() {
            StringBuilder sb = new StringBuilder();
            sb.append("{\"type\":").append(jsonStr(type));
            sb.append(",\"packageName\":").append(jsonStr(packageName));
            sb.append(",\"processName\":").append(jsonStr(processName));
            sb.append(",\"pid\":").append(pid);
            sb.append(",\"thread\":").append(jsonStr(thread));
            sb.append(",\"exceptionClass\":").append(jsonStr(exceptionClass));
            sb.append(",\"message\":").append(jsonStr(message));
            sb.append(",\"causedBy\":").append(jsonStr(causedBy));
            sb.append(",\"topFrames\":").append(jsonStrArray(topFrames));
            sb.append(",\"related\":").append(related);
            sb.append(",\"lineNo\":").append(lineNo);
            sb.append('}');
            return sb.toString();
        }
    }

    public static final class CrashReport {
        public final String targetPackage;
        public final List<Incident> incidents;

        CrashReport(String targetPackage, List<Incident> incidents) {
            this.targetPackage = nz(targetPackage);
            this.incidents = incidents;
        }

        public int fatalCount() { return countType("FATAL"); }
        public int anrCount() { return countType("ANR"); }

        private int countType(String type) {
            int n = 0;
            for (Incident i : incidents) if (type.equals(i.type)) n++;
            return n;
        }

        public int relatedCount() {
            int n = 0;
            for (Incident i : incidents) if (i.related) n++;
            return n;
        }

        /** 目标包是否出现崩溃/ANR（targetPackage 为空时恒 false）。 */
        public boolean hasRelatedCrash() { return relatedCount() > 0; }

        /** 只留与目标包相关的事件。 */
        public List<Incident> relatedIncidents() {
            ArrayList<Incident> out = new ArrayList<Incident>();
            for (Incident i : incidents) if (i.related) out.add(i);
            return out;
        }

        public String toText() {
            StringBuilder sb = new StringBuilder();
            sb.append("崩溃日志分析");
            if (targetPackage.length() > 0) {
                sb.append("（目标包 ").append(targetPackage).append('）');
            }
            sb.append(": FATAL ").append(fatalCount())
              .append(" / ANR ").append(anrCount())
              .append("，与目标包相关 ").append(relatedCount())
              .append(" 条\n");
            if (incidents.isEmpty()) {
                sb.append("未发现 FATAL EXCEPTION / ANR。\n");
            }
            for (Incident i : incidents) sb.append(i.toText());
            return sb.toString();
        }

        public String toJson() {
            StringBuilder sb = new StringBuilder();
            sb.append("{\"targetPackage\":").append(jsonStr(targetPackage));
            sb.append(",\"fatalCount\":").append(fatalCount());
            sb.append(",\"anrCount\":").append(anrCount());
            sb.append(",\"relatedCount\":").append(relatedCount());
            sb.append(",\"incidents\":[");
            for (int i = 0; i < incidents.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append(incidents.get(i).toJson());
            }
            sb.append("]}");
            return sb.toString();
        }
    }

    /**
     * 去掉 logcat 行前缀，返回消息体。支持：
     * threadtime "12-21 20:00:00.123  1234  1234 E AndroidRuntime: msg"、
     * brief "E/AndroidRuntime( 1234): msg"、无前缀原文。
     */
    private static String stripLogcatPrefix(String line) {
        String s = line;
        // threadtime: MM-DD HH:MM:SS.mmm pid tid level tag: msg
        if (s.length() > 18 && Character.isDigit(s.charAt(0))
                && s.charAt(2) == '-' && s.charAt(5) == ' ') {
            int colon = s.indexOf(": ", 18);
            if (colon > 0) return s.substring(colon + 2);
            return s;
        }
        // brief: L/tag( pid): msg
        if (s.length() > 4 && s.charAt(1) == '/'
                && "VDIWEF".indexOf(s.charAt(0)) >= 0) {
            int close = s.indexOf("): ");
            if (close > 0) return s.substring(close + 3);
        }
        return s;
    }

    private static boolean looksLikeExceptionLine(String trimmed,
                                                  String[] outClassMsg) {
        // java.lang.NullPointerException: msg / com.x.MyError / ...Throwable
        String head = trimmed;
        String msg = "";
        int colon = trimmed.indexOf(": ");
        if (colon > 0) {
            head = trimmed.substring(0, colon);
            msg = trimmed.substring(colon + 2);
        } else if (trimmed.endsWith(":")) {
            head = trimmed.substring(0, trimmed.length() - 1);
        }
        if (!head.matches("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)+")) {
            return false;
        }
        String simple = head.substring(head.lastIndexOf('.') + 1);
        if (!(simple.endsWith("Exception") || simple.endsWith("Error")
                || simple.endsWith("Throwable"))) {
            return false;
        }
        outClassMsg[0] = head;
        outClassMsg[1] = msg;
        return true;
    }

    private static boolean isRelated(Incident inc, String targetPackage,
                                     List<String> allFrames) {
        if (targetPackage == null || targetPackage.length() == 0) return false;
        if (targetPackage.equals(inc.packageName)) return true;
        if (inc.processName.startsWith(targetPackage + ":")) return true;
        for (String frame : allFrames) {
            if (frame.startsWith(targetPackage + ".")) return true;
        }
        return false;
    }

    /**
     * 从 logcat 文本提取 FATAL EXCEPTION 与 ANR 事件。
     *
     * @param logcatText    logcat 原文（threadtime / brief / 无前缀均可，null 按空处理）
     * @param targetPackage 目标包名；为空时 related 恒 false
     *
     * <p>相关性判定：事件包名等于目标包、进程为目标包子进程（pkg:xxx）、
     * 或任一堆栈帧在目标包内。同一崩溃在 logcat 中重复出现会各记一条，
     * 调用方可按 packageName+exceptionClass+topFrames 去重。</p>
     */
    public static CrashReport analyzeLogcat(String logcatText,
                                            String targetPackage) {
        ArrayList<Incident> incidents = new ArrayList<Incident>();
        String target = nz(targetPackage).trim();
        if (logcatText == null || logcatText.length() == 0) {
            return new CrashReport(target, incidents);
        }
        String[] rawLines = logcatText.split("\n", -1);
        String[] lines = new String[rawLines.length];
        for (int i = 0; i < rawLines.length; i++) {
            String l = rawLines[i];
            if (l.endsWith("\r")) l = l.substring(0, l.length() - 1);
            lines[i] = stripLogcatPrefix(l);
        }

        int i = 0;
        while (i < lines.length) {
            String trimmed = lines[i].trim();
            if (trimmed.startsWith("FATAL EXCEPTION")) {
                Incident inc = new Incident();
                inc.type = "FATAL";
                inc.lineNo = i + 1;
                int colon = trimmed.indexOf(':');
                if (colon >= 0) inc.thread = trimmed.substring(colon + 1).trim();
                ArrayList<String> allFrames = new ArrayList<String>();
                int j = i + 1;
                // 向后收集 Process / 异常 / 堆栈，直到不属于本事件的行
                while (j < lines.length && j <= i + 200) {
                    String t = lines[j].trim();
                    if (t.startsWith("FATAL EXCEPTION")
                            || t.startsWith("ANR in ")) break;
                    if (t.startsWith("Process:")) {
                        String rest = t.substring("Process:".length()).trim();
                        int comma = rest.indexOf(',');
                        inc.processName = (comma >= 0
                                ? rest.substring(0, comma) : rest).trim();
                        inc.packageName = packageOfProcess(inc.processName);
                        int pidIdx = rest.indexOf("PID:");
                        if (pidIdx >= 0) {
                            inc.pid = parseIntSafe(
                                    rest.substring(pidIdx + 4).trim(), -1);
                        }
                        j++;
                        continue;
                    }
                    if (t.startsWith("at ") && t.length() > 3) {
                        String frame = t.substring(3).trim();
                        allFrames.add(frame);
                        if (inc.topFrames.size() < 5) inc.topFrames.add(frame);
                        j++;
                        continue;
                    }
                    if (t.startsWith("Caused by:")) {
                        String[] cm = new String[2];
                        String rest = t.substring("Caused by:".length()).trim();
                        if (looksLikeExceptionLine(rest, cm)) {
                            inc.causedBy = cm[0];
                        }
                        j++;
                        continue;
                    }
                    if (t.startsWith("Suppressed:")
                            || t.startsWith("... ")) {
                        j++;
                        continue;
                    }
                    String[] cm = new String[2];
                    if (looksLikeExceptionLine(t, cm)) {
                        if (inc.exceptionClass.length() == 0) {
                            inc.exceptionClass = cm[0];
                            inc.message = cm[1];
                        }
                        j++;
                        continue;
                    }
                    // 其它行：异常尚未出现时容忍少量噪声行，出现后视为事件结束
                    if (inc.exceptionClass.length() == 0 && j <= i + 3) {
                        j++;
                        continue;
                    }
                    break;
                }
                inc.related = isRelated(inc, target, allFrames);
                incidents.add(inc);
                i = Math.max(j, i + 1);
                continue;
            }
            int anrIdx = trimmed.indexOf("ANR in ");
            if (anrIdx >= 0 && (anrIdx == 0 || trimmed.charAt(anrIdx - 1) == ' '
                    || trimmed.charAt(anrIdx - 1) == ':')) {
                Incident inc = new Incident();
                inc.type = "ANR";
                inc.lineNo = i + 1;
                String rest = trimmed.substring(anrIdx + "ANR in ".length()).trim();
                // "com.x (com.x/.MainActivity)" / "com.x:remote" / "com.x"
                String proc = firstToken(rest);
                inc.processName = proc;
                inc.packageName = packageOfProcess(proc);
                int j = i + 1;
                while (j < lines.length && j <= i + 30) {
                    String t = lines[j].trim();
                    if (t.startsWith("FATAL EXCEPTION")
                            || t.contains("ANR in ")) break;
                    if (t.startsWith("PID:")) {
                        inc.pid = parseIntSafe(
                                t.substring(4).trim(), inc.pid);
                        j++;
                        continue;
                    }
                    if (t.startsWith("Reason:")) {
                        inc.message = t.substring("Reason:".length()).trim();
                        j++;
                        continue;
                    }
                    if (t.startsWith("Load:") || t.startsWith("CPU usage")
                            || t.startsWith("DALVIK") || t.startsWith("-----")) {
                        break;
                    }
                    // ANR 后常见噪声行容忍几行，之后结束
                    if (inc.message.length() == 0 && j <= i + 5) {
                        j++;
                        continue;
                    }
                    break;
                }
                inc.related = isRelated(inc, target,
                        Collections.<String>emptyList());
                incidents.add(inc);
                i = Math.max(j, i + 1);
                continue;
            }
            i++;
        }
        return new CrashReport(target, incidents);
    }

    /** com.x:remote -> com.x；com.x -> com.x。 */
    private static String packageOfProcess(String process) {
        String p = nz(process).trim();
        int colon = p.indexOf(':');
        return colon >= 0 ? p.substring(0, colon) : p;
    }

    private static int parseIntSafe(String s, int def) {
        String t = nz(s).trim();
        int end = 0;
        while (end < t.length() && Character.isDigit(t.charAt(end))) end++;
        if (end == 0) return def;
        try {
            return Integer.parseInt(t.substring(0, end));
        } catch (NumberFormatException e) {
            return def;
        }
    }

    /** 从 logcat 文件分析（UTF-8 读取）。 */
    public static CrashReport analyzeLogcatFile(File logFile,
                                                String targetPackage)
            throws IOException {
        if (logFile == null || !logFile.isFile()) {
            throw new IOException("logcat 文件不存在: " + logFile);
        }
        return analyzeLogcat(readAllText(logFile), targetPackage);
    }
}
