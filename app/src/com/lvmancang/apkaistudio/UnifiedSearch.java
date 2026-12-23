package com.lvmancang.apkaistudio;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.CharsetDecoder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * v4.4.2 第3阶段：统一搜索纯逻辑。
 *
 * <p>一个入口跨全部 classes*.dex（类/方法/字段/字符串池，经
 * DexIndex 文件窗口源索引，不整份 dex 进堆）+ 工作区文本
 * （assets/res/根目录文本，逐行流式读，不 readAllBytes、不设
 * 512KB 跳过上限；二进制/超长行明示跳过计数）。结果带结构化
 * 跳转目标：方法/类 -> smali 导出参数（owner/name/signature/
 * dexName），文件 -> path+line，字符串/字段 -> 所属 dex 与原文，
 * 前端点行即可跳编辑。total 为真实总数（不受 limit 截断），
 * 分 kind 计数；单 dex/单文件失败进 errors 不拖垮整次。</p>
 */
public final class UnifiedSearch {
    private UnifiedSearch() {}

    public static final int DEFAULT_LIMIT = 300;
    /** 单行扫描上限（字符）：超长行截断扫描并计数，不整行进堆爆内存。 */
    static final int MAX_LINE_CHARS = 65536;

    public static final class Hit {
        public String kind = "";      // class/method/field/string/arsc/file
        public String title = "";
        public String detail = "";
        public String dexName = "";   // dex 类命中所在 dex（文件命中为空）
        public String owner = "";     // 跳转：类描述符
        public String name = "";      // 跳转：方法/字段名
        public String signature = ""; // 跳转：方法签名
        public boolean defined;
        public String path = "";      // 跳转：文件绝对路径
        public int line;              // 跳转：行号（1 起，0=文件名命中）
    }

    public static final class Result {
        public final List<Hit> hits = new ArrayList<Hit>();
        public final Map<String, Integer> totalByKind =
                new LinkedHashMap<String, Integer>();
        public int total;
        public boolean truncated;
        public final List<String> errors = new ArrayList<String>();
        public int dexCount;
        public int filesScanned;
        public int filesSkippedBinary;
        public int longLinesTruncated;
        public final Map<String, Integer> shownByKind =
                new LinkedHashMap<String, Integer>();
        /** 按 kind 分桶候选（每子桶上限 limit），末尾两级轮转：
         *  先在 6 个 kind 间公平分配，kind 内再在子桶（arsc 条目/
         *  孤儿、file 各路径）间轮转，防先搜 kind 或单文件占满
         *  全局 limit 饿死后排 kind/文件。 */
        void count(String kind) {
            total++;
            Integer n = totalByKind.get(kind);
            totalByKind.put(kind, n == null ? 1 : n + 1);
        }
        final Map<String, Map<String, List<Hit>>> buckets =
                new LinkedHashMap<String, Map<String, List<Hit>>>();
        void add(String bucket, Hit h, int limit) {
            Map<String, List<Hit>> bySub = buckets.get(h.kind);
            if (bySub == null) {
                bySub = new LinkedHashMap<String, List<Hit>>();
                buckets.put(h.kind, bySub);
            }
            List<Hit> b = bySub.get(bucket);
            if (b == null) {
                b = new ArrayList<Hit>();
                bySub.put(bucket, b);
            }
            if (b.size() < limit) b.add(h);
        }
        /** 两级轮转分配直至 limit/全空，单 kind 自动回填满；
         *  输出按 kind 序、kind 内按子桶序分组。 */
        void finish(int limit) {
            Map<String, Map<String, Integer>> take =
                    new LinkedHashMap<String, Map<String, Integer>>();
            Map<String, Integer> subCursor =
                    new LinkedHashMap<String, Integer>();
            int left = limit;
            boolean progressed = true;
            while (left > 0 && progressed) {
                progressed = false;
                for (Map.Entry<String, Map<String, List<Hit>>> ke
                        : buckets.entrySet()) {
                    if (left <= 0) break;
                    String kind = ke.getKey();
                    List<String> subs =
                            new ArrayList<String>(ke.getValue().keySet());
                    Integer sc = subCursor.get(kind);
                    int startAt = sc == null ? 0 : sc.intValue();
                    for (int i = 0; i < subs.size(); i++) {
                        String sub = subs.get((startAt + i) % subs.size());
                        Map<String, Integer> bySubTake = take.get(kind);
                        if (bySubTake == null) {
                            bySubTake =
                                    new LinkedHashMap<String, Integer>();
                            take.put(kind, bySubTake);
                        }
                        Integer t = bySubTake.get(sub);
                        int cur = t == null ? 0 : t.intValue();
                        if (cur < ke.getValue().get(sub).size()) {
                            bySubTake.put(sub, Integer.valueOf(cur + 1));
                            subCursor.put(kind, Integer.valueOf(
                                    (startAt + i + 1) % subs.size()));
                            left--;
                            progressed = true;
                            break;
                        }
                    }
                }
            }
            for (Map.Entry<String, Map<String, List<Hit>>> ke
                    : buckets.entrySet()) {
                Map<String, Integer> bySubTake = take.get(ke.getKey());
                int shown = 0;
                for (Map.Entry<String, List<Hit>> se
                        : ke.getValue().entrySet()) {
                    Integer t = bySubTake == null
                            ? null : bySubTake.get(se.getKey());
                    int cur = t == null ? 0 : t.intValue();
                    for (int i = 0; i < cur; i++)
                        hits.add(se.getValue().get(i));
                    shown += cur;
                }
                if (shown > 0)
                    shownByKind.put(ke.getKey(), Integer.valueOf(shown));
            }
            truncated = total > hits.size();
        }
    }

    /** 取消检查点：调用方传 Thread 中断检查，桌面测试传 null。 */
    public interface CancelCheck { void check() throws InterruptedException; }

    /** 大小写不敏感包含，无整串 toLowerCase 拷贝（v4.4.27：旧版对每个
     *  类/方法/字段/字符串/文件行整串拷贝，大包并行搜索堆 142MB→511MB
     *  OOM）。kwLower 须已小写。 */
    static boolean containsIgnoreCase(String text, String kwLower) {
        if (text == null || kwLower == null) return false;
        int n = text.length(), m = kwLower.length();
        if (m == 0) return true;
        if (m > n) return false;
        for (int i = 0; i <= n - m; i++)
            if (text.regionMatches(true, i, kwLower, 0, m)) return true;
        return false;
    }

    private static boolean hit(String text, String kwLower) {
        return containsIgnoreCase(text, kwLower);
    }

    /** arsc 整份读入上限：min(32MB, 堆上限/8)（v4.4.27，旧版 256MB
     *  整份 readAllBytes + Table.parse 展开是 OOM 放大因素）。 */
    static long arscCapBytes() {
        long heapCap = Runtime.getRuntime().maxMemory() / 8;
        return Math.min(32L * 1024 * 1024, Math.max(heapCap, 1024 * 1024));
    }

    private static String cap(String s, int max) {
        if (s == null) return "";
        return s.length() > max ? s.substring(0, max) + "…(共"
                + s.length() + "字)" : s;
    }

    /**
     * 统一搜索。idx 可为 null（工作区无 dex 时只搜文件）；
     * dexNames 与 idx 内 dex 序一致（dexIndex -> 文件名）。
     */
    public static Result search(File workspace, String keyword, int limit,
                                DexIndex idx, List<String> dexNames,
                                CancelCheck cancel)
            throws InterruptedException {
        if (keyword == null || keyword.trim().isEmpty())
            throw new IllegalArgumentException("填关键词");
        if (limit <= 0) limit = DEFAULT_LIMIT;
        String kw = keyword.trim().toLowerCase(Locale.ROOT);
        Result r = new Result();
        if (idx != null) searchDex(r, kw, limit, idx, dexNames, cancel);
        if (workspace != null && workspace.isDirectory()) {
            searchArsc(r, workspace, kw, limit, cancel);
            searchFiles(r, workspace, workspace, kw, limit, cancel);
        }
        r.finish(limit);
        return r;
    }

    private static String dexName(List<String> names, int dexIndex) {
        if (names != null && dexIndex >= 0 && dexIndex < names.size())
            return names.get(dexIndex);
        return dexIndex >= 0 ? "dex" + dexIndex : "";
    }

    private static void searchDex(Result r, String kw, int limit,
                                  DexIndex idx, List<String> dexNames,
                                  CancelCheck cancel)
            throws InterruptedException {
        r.dexCount = idx.dexCount();
        for (DexIndex.ClassEntry e : idx.classes()) {
            if (cancel != null) cancel.check();
            if (!hit(e.descriptor, kw)) continue;
            r.count("class");
            {
                Hit h = new Hit();
                h.kind = "class";
                h.title = e.descriptor;
                h.defined = e.defined;
                h.owner = e.descriptor;
                h.dexName = dexName(dexNames, e.dexIndex);
                h.detail = (e.defined ? "[defined] " : "[referenced] ")
                        + h.dexName
                        + (e.superclass != null ? " extends " + e.superclass : "");
                r.add("class", h, limit);
            }
        }
        for (DexIndex.MethodEntry e : idx.methods()) {
            if (cancel != null) cancel.check();
            if (!hit(e.full, kw)) continue;
            r.count("method");
            {
                Hit h = new Hit();
                h.kind = "method";
                h.title = e.full;
                h.defined = e.defined;
                h.owner = e.owner;
                h.name = e.name;
                h.signature = e.signature;
                h.dexName = dexName(dexNames, e.dexIndex);
                h.detail = (e.defined ? "[defined] " : "[referenced] ")
                        + h.dexName
                        + (e.definitionCount > 1
                            ? " 重复定义×" + e.definitionCount : "");
                r.add("method", h, limit);
            }
        }
        for (DexIndex.FieldEntry e : idx.fields()) {
            if (cancel != null) cancel.check();
            if (!hit(e.full, kw)) continue;
            r.count("field");
            {
                Hit h = new Hit();
                h.kind = "field";
                h.title = e.full;
                h.defined = e.defined;
                h.owner = e.owner;
                h.name = e.name;
                h.dexName = dexName(dexNames, e.dexIndex);
                h.detail = (e.defined ? "[defined] " : "[referenced] ")
                        + h.dexName;
                r.add("field", h, limit);
            }
        }
        for (String s : idx.strings()) {
            if (cancel != null) cancel.check();
            if (!hit(s, kw)) continue;
            r.count("string");
            {
                Hit h = new Hit();
                h.kind = "string";
                h.title = cap(s, 500);
                h.detail = "dex 字符串池（整串等长替换入口见 Dex 卡）";
                r.add("string", h, limit);
            }
        }
    }

    /** resources.arsc 条目级搜索（v4.4.15）：跨 package/config 搜全部
     *  资源条目（value/key/type/package/resId），命中带 resId 与
     *  package:type/key cfg 定位；无条目引用的孤儿池字符串单独报，
     *  不与条目 value 重复计数。缺失不报错；存在但符号链接/非常规
     *  文件、解析失败进 errors 明示未搜；取消（InterruptedException）
     *  不吞，直接上抛。 */
    private static void searchArsc(Result r, File workspace, String kw,
                                   int limit, CancelCheck cancel)
            throws InterruptedException {
        File f = new File(workspace, "resources.arsc");
        try {
            // 存在但符号链接/非常规文件：明示未搜，不静默跳过
            // （符号链接不跟随，防跳出工作区；缺失才不报错）
            if (java.nio.file.Files.isSymbolicLink(f.toPath())) {
                r.errors.add("resources.arsc 是符号链接，未搜 arsc 条目"
                        + "（不跟随符号链接）");
                return;
            }
            if (!java.nio.file.Files.exists(f.toPath())) return;
            if (!java.nio.file.Files.isRegularFile(f.toPath())) {
                r.errors.add("resources.arsc 不是常规文件，未搜 arsc 条目");
                return;
            }
        } catch (Exception e) {
            r.errors.add("resources.arsc 状态检查失败，未搜 arsc 条目: "
                    + e.getMessage());
            return;
        }
        if (cancel != null) cancel.check();
        try {
            long arscCap = arscCapBytes();
            if (f.length() > arscCap) {
                r.errors.add("resources.arsc 过大（" + f.length()
                        + " 字节，上限 " + arscCap
                        + "=min(32MB,堆上限/8)）未搜 arsc 条目"
                        + "（防整份读入爆堆，其余 dex/文件已搜）");
                return;
            }
            byte[] data = java.nio.file.Files.readAllBytes(f.toPath());
            Arsc.EntrySearch es = Arsc.searchEntries(data, kw, limit);
            for (int i = 0; i < es.total + es.orphanTotal; i++)
                r.count("arsc");
            for (Arsc.StringEntry e : es.entries) {
                Hit h = new Hit();
                h.kind = "arsc";
                // value 口径：仅简单字符串（dataType=0x03 且索引合法）
                // 加引号；bag 摘要/非字符串格式化值/非法索引明示
                // 不加引号，不冒充简单字符串
                boolean simpleString = !e.complex && e.dataType == 0x03
                        && e.stringIndex >= 0;
                h.title = e.resIdText() + " " + e.packageName + ":"
                        + e.typeName + "/" + e.key
                        + (e.value.isEmpty() ? ""
                                : simpleString
                                        ? " = \"" + cap(e.value, 200) + "\""
                                        : " = " + cap(e.value, 200));
                h.detail = "resources.arsc 条目 cfg" + e.configIndex
                        + (e.stringIndex >= 0
                                ? " 全局池[" + e.stringIndex + "]"
                                : e.stringIndex == -2
                                        ? " 非法字符串索引（越界）"
                                : e.complex ? " complex/bag 条目"
                                : " dataType=0x"
                                        + Integer.toHexString(e.dataType))
                        + "（改值见资源卡 setEntry）";
                h.path = f.getAbsolutePath();
                h.name = e.key;
                h.owner = e.packageName + ":" + e.typeName;
                r.add("arsc", h, limit);
            }
            for (Arsc.Entry e : es.orphans) {
                Hit h = new Hit();
                h.kind = "arsc";
                h.title = cap(e.value, 500);
                h.detail = "resources.arsc 全局池 [" + e.index
                        + "]（无条目引用，改值见资源卡）";
                h.path = f.getAbsolutePath();
                r.add("arsc-orphan", h, limit);
            }
        } catch (Throwable e) {
            // 取消不吞：InterruptedException 直接上抛；Arsc 内部以
            // 中断标志抛 IllegalArgumentException("已取消（中断）")
            // 时同样转回 InterruptedException，不记成解析失败。
            // OOM 等 Throwable 转 errors 明示未搜，不崩整次搜索。
            if (e instanceof InterruptedException)
                throw (InterruptedException) e;
            if (Thread.currentThread().isInterrupted()
                    || (e.getMessage() != null
                            && e.getMessage().contains("已取消")))
                throw new InterruptedException("统一搜索已取消（arsc）");
            r.errors.add("resources.arsc "
                    + (e instanceof OutOfMemoryError
                        ? "内存不足未搜 arsc 条目（已跳过，其余结果保留）"
                        : "解析失败未搜 arsc 条目: " + e.getMessage()));
        }
    }

    private static boolean isTextName(String lower) {
        return lower.endsWith(".xml") || lower.endsWith(".json")
                || lower.endsWith(".txt") || lower.endsWith(".html")
                || lower.endsWith(".js") || lower.endsWith(".java")
                || lower.endsWith(".smali") || lower.endsWith(".properties")
                || lower.endsWith(".md") || lower.endsWith(".css")
                || lower.endsWith(".ini") || lower.endsWith(".cfg")
                || lower.endsWith(".yml") || lower.endsWith(".yaml")
                || lower.endsWith(".csv") || lower.endsWith(".sh");
    }

    private static void searchFiles(Result r, File root, File dir, String kw,
                                    int limit, CancelCheck cancel)
            throws InterruptedException {
        File[] fs = dir.listFiles();
        if (fs == null) return;
        Arrays.sort(fs, new Comparator<File>() {
            public int compare(File a, File b) {
                return a.getName().compareTo(b.getName());
            }
        });
        for (File f : fs) {
            if (cancel != null) cancel.check();
            String dn = f.getName();
            if (dn.equals(".snapshots") || dn.equals("out")
                    || dn.equals(".sandbox")
                    || dn.equals("_splits")) continue;
            // 符号链接不跟随（防跳出工作区/环），与 searchDir 同口径
            try {
                if (java.nio.file.Files.isSymbolicLink(f.toPath())) continue;
            } catch (Exception ignored) { continue; }
            if (f.isDirectory()) {
                searchFiles(r, root, f, kw, limit, cancel);
                continue;
            }
            if (!f.isFile()) continue;
            String rel = root.toPath().relativize(f.toPath()).toString();
            // 文件名命中（assets 等任意文件，含二进制名）
            if (hit(rel, kw)) {
                r.count("file");
                {
                    Hit h = new Hit();
                    h.kind = "file";
                    h.title = rel;
                    h.detail = "文件名命中";
                    h.path = f.getAbsolutePath();
                    h.line = 0;
                    r.add("file:" + rel, h, limit);
                }
            }
            if (!isTextName(dn.toLowerCase(Locale.ROOT))) continue;
            if (dn.toLowerCase(Locale.ROOT).endsWith(".dex")) continue;
            scanTextFile(r, f, rel, kw, limit, cancel);
        }
    }

    /** 分段流式扫描（v4.4.27）：8K 字符块 + KMP 增量匹配，超长单行
     *  （app-service.js 类）不整行进堆、不整行 toLowerCase；行号/每行
     *  命中计数/超长行计数口径与旧 readLine 版一致（\r、\r\n、\n 均
     *  为行终止；含 NUL 的行判二进制：该行不计数并中止本文件，已计数
     *  的前行保留）。detail 只留行首非空白起 500 字 + 真实修剪长。
     *  单文件 Throwable（含 OOM）进 errors，不拖垮整次搜索。 */
    private static void scanTextFile(Result r, File f, String rel, String kw,
                                     int limit, CancelCheck cancel)
            throws InterruptedException {
        CharsetDecoder dec = Charset.forName("UTF-8").newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE);
        // KMP 失败函数（kw 已小写，喂入字符逐个 toLowerCase 比对）
        int m = kw.length();
        int[] fail = new int[m];
        for (int a = 1, b = 0; a < m; a++) {
            while (b > 0 && kw.charAt(a) != kw.charAt(b)) b = fail[b - 1];
            if (kw.charAt(a) == kw.charAt(b)) b++;
            fail[a] = b;
        }
        java.io.Reader rd = null;
        try {
            rd = new java.io.BufferedReader(new InputStreamReader(
                    new FileInputStream(f), dec), 8192);
            r.filesScanned++;
            char[] buf = new char[8192];
            int lineNo = 1;
            long lineLen = 0;          // 本行字符数（不含终止符）
            boolean lineHasChars = false;
            boolean hitLine = false;
            int kmp = 0;
            StringBuilder head = new StringBuilder(); // 首非空白起 <=500 字
            long firstNonWs = -1, lastNonWs = -1;
            boolean skipLf = false;    // \r 后吞掉紧跟的 \n
            int n;
            while ((n = rd.read(buf)) >= 0) {
                if (cancel != null) cancel.check(); // 每 8K 字符取消点
                for (int i = 0; i < n; i++) {
                    char c = buf[i];
                    if (skipLf) {
                        skipLf = false;
                        if (c == '\n') continue;
                    }
                    if (c == '\0') {
                        r.filesSkippedBinary++;
                        return;
                    }
                    if (c == '\n' || c == '\r') {
                        if (c == '\r') skipLf = true;
                        // 行结束：结算本行（空行也占行号）
                        if (lineLen > MAX_LINE_CHARS)
                            r.longLinesTruncated++;
                        if (hitLine) addFileHit(r, f, rel, lineNo, head,
                                firstNonWs, lastNonWs, limit);
                        lineNo++;
                        lineLen = 0;
                        lineHasChars = false;
                        hitLine = false;
                        kmp = 0;
                        head.setLength(0);
                        firstNonWs = -1;
                        lastNonWs = -1;
                        continue;
                    }
                    lineHasChars = true;
                    if (!Character.isWhitespace(c)) {
                        if (firstNonWs < 0) firstNonWs = lineLen;
                        lastNonWs = lineLen;
                    }
                    if (firstNonWs >= 0 && head.length() < 500)
                        head.append(c);
                    lineLen++;
                    if (!hitLine && m > 0) {
                        char lc = Character.toLowerCase(c);
                        while (kmp > 0 && lc != kw.charAt(kmp))
                            kmp = fail[kmp - 1];
                        if (lc == kw.charAt(kmp)) kmp++;
                        if (kmp == m) { hitLine = true; kmp = 0; }
                    }
                }
            }
            // 末行无终止符：有字符才结算（与 readLine 口径一致）
            if (lineHasChars) {
                if (lineLen > MAX_LINE_CHARS) r.longLinesTruncated++;
                if (hitLine) addFileHit(r, f, rel, lineNo, head,
                        firstNonWs, lastNonWs, limit);
            }
        } catch (InterruptedException e) {
            throw e; // 取消不吞
        } catch (Throwable e) {
            r.errors.add(rel + ": " + (e instanceof OutOfMemoryError
                    ? "内存不足，本文件未搜完（其余结果保留）"
                    : e.getMessage() == null
                        ? e.getClass().getSimpleName() : e.getMessage()));
        } finally {
            if (rd != null) try { rd.close(); } catch (Exception ignored) {}
        }
    }

    private static void addFileHit(Result r, File f, String rel, int lineNo,
                                   StringBuilder head, long firstNonWs,
                                   long lastNonWs, int limit) {
        r.count("file");
        Hit h = new Hit();
        h.kind = "file";
        h.title = rel + ":" + lineNo;
        long trimmedLen = firstNonWs < 0 ? 0 : lastNonWs - firstNonWs + 1;
        String shown = head.toString();
        if (trimmedLen <= 500) {
            h.detail = shown.length() > trimmedLen
                    ? shown.substring(0, (int) trimmedLen) : shown;
        } else {
            h.detail = (shown.length() > 500
                    ? shown.substring(0, 500) : shown)
                    + "…(共" + trimmedLen + "字)";
        }
        h.path = f.getAbsolutePath();
        h.line = lineNo;
        r.add("file:" + rel, h, limit);
    }
}
