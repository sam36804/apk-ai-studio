package com.lvmancang.apkaistudio;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * 资料包临时下载分析（v5.3.3/code128，Eva 设计 b43245efc7d3 MVP）：
 * 本地文件工具优先（v5.3.2 capture_stats/search/get 不变），链接路径
 * 是可选增强。MVP 范围：工坊把 manifest.json + task.md + capture.json
 * + capture_summary.md（+ notes.md 如有）白名单打包 zip，上传现有
 * 中转站 hub（不新搭服务器），回下载核大小+sha256 一致才生成临时
 * 下载链接与固定提示词；对话只发链接+模板+摘要（≤2000 字），不整包
 * 拼文字。过期默认 24 小时，MVP 工坊本地记条目 ID+过期时间，下次
 * 打开抓包页标记过期并提示手动删（hub 无删除接口时不假报已删）。
 *
 * 口径不变：个人版完整数据不脱敏（capture.json 原文），公开版打包前
 * 脱敏（capture 走脱敏 schema v1，task/notes 密钥/邮箱/手机号打码），
 * 口径绑构建变体盲注入标记，UI 无开关、桥参数不能切换。资料包不含
 * 个人提示词、CA 私钥、API Key、签名钥匙：白名单制，清单外文件
 * 不进包。服务器地址/令牌只存本地设置、默认空、无硬编码域名；令牌
 * 可选（空不拒绝，填了带 X-Capture-Token header，绝不进链接 URL）。
 * 失败明示：上传/回核不一致重传一次仍失败降级本地文件工具分析，
 * 不发坏链接；包 >20MB 拒绝上传明示拆分/摘要降级，不截断冒充。
 *
 * 纯逻辑、无 Android 依赖、Java 8 语法，桌面可测。网络/落盘在
 * MainActivity 桥接层。
 */
public final class BundleBlock {
    private BundleBlock() {}

    public static final int BUNDLE_VERSION = 1;
    public static final String BUNDLE_TAG = "tag=bundle-v1";
    /** 过期默认 24 小时（设计 §5/§14 推荐项，用户已拍板）。 */
    public static final long EXPIRY_MILLIS = 24L * 60 * 60 * 1000;
    /** 单包目标 ≤20MB（设计 §4，防隧道截断），超限拒绝不截断。 */
    public static final int MAX_BUNDLE_BYTES = 20 * 1024 * 1024;
    /** 对话发送上限：链接+模板+摘要 ≤2000 字（设计 §13.2）。 */
    public static final int CONVERSATION_MAX_CHARS = 2000;
    /** 上传作者标记（非个人身份，条目来源可辨）。 */
    public static final String BUNDLE_AUTHOR = "apk-ai-studio";
    /** 白名单：只有这些文件可进包（设计 §9），其余一律拒绝。不可变。 */
    public static final java.util.Set<String> WHITELIST =
            java.util.Collections.unmodifiableSet(
                    new java.util.LinkedHashSet<String>(
                            java.util.Arrays.asList(
                                    "manifest.json", "task.md",
                                    "capture.json", "capture_summary.md",
                                    "notes.md")));
    /** 明确禁止进包的文件名特征（双保险，白名单已排除）。 */
    private static final String[] FORBIDDEN = {
        "personal_prompt", ".keystore", ".jks", ".pem", ".key",
        "ca_private", "api_key", "apikey", "secret", "token.txt"
    };

    /**
     * 固定提示词模板（设计 §6 全文）。存工坊设置可改，改坏（缺
     * {url}/{sha256} 占位）保存时拒绝，保留恢复默认。
     */
    public static final String DEFAULT_PROMPT_TEMPLATE =
        "【资料包分析任务】\n"
        + "资料包下载地址：{url}\n"
        + "资料包 sha256：{sha256}\n"
        + "任务类型：{task_type}（如：抓包定位屏蔽 / APK结构分析 / 广告判定）\n"
        + "目标包名：{package}\n"
        + "\n"
        + "执行要求：\n"
        + "1. 先下载资料包到工作区，校验 sha256 与上一致，不一致停下报告，不要继续。\n"
        + "2. 解包后先读 manifest.json 和 task.md，再按清单分段读其余文件；大文件用搜索/分页读，不要整文件塞上下文。\n"
        + "3. 摘要里已有结论不要重复推导；证据不足时明说缺什么，不要编造。\n"
        + "4. 分析结果按 task.md 要求的格式输出：结论、证据（文件+位置）、置信度、建议动作、风险。\n"
        + "5. 只分析不执行：不改包、不装插件、不删文件。建议动作等用户在工坊预览确认后再做。\n"
        + "6. 读不到/下载失败/校验不一致时，直接报告失败原因，不要用猜测补齐。";

    public static class BundleFile {
        public String name = "";
        public long size = 0;
        public String sha256 = "";
    }

    public static class BundleResult {
        public byte[] zipBytes = new byte[0];
        /** 本地文件名 bundle-<任务类型slug>-<时间戳>.zip（设计 §3）。 */
        public String fileName = "";
        /** hub 条目名 bundle-<时间戳>.zip（设计 §4）。 */
        public String hubName = "";
        public String title = "", note = "";
        public String taskType = "", targetPackage = "", mode = "";
        public long createdAtMillis = 0, expiresAtMillis = 0;
        public String createdAt = "", expiresAt = "";
        public String sha256 = "";
        public String manifestJson = "", summaryMd = "";
        /** manifest.files（不含 manifest.json 自身，见 manifestNote）。 */
        public List<BundleFile> files = new ArrayList<BundleFile>();
        public List<String> warnings = new ArrayList<String>();
    }

    /** 工坊本地过期注册表一条（设计 §5 MVP：记 ID+过期，标记清理）。 */
    public static class BundleRecord {
        public String itemId = "", hubName = "", title = "", url = "";
        public String taskType = "", targetPackage = "", mode = "";
        public String sha256 = "";
        public long size = 0;
        public long createdAtMillis = 0, expiresAtMillis = 0;
        /** active / expired-pending-manual-delete / deleted-manual */
        public String status = "active";
    }

    static String iso(long millis) {
        SimpleDateFormat f = new SimpleDateFormat(
                "yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US);
        f.setTimeZone(TimeZone.getDefault());
        return f.format(new Date(millis));
    }

    static String stamp(long millis) {
        return new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
                .format(new Date(millis));
    }

    /** 任务类型 slug（文件名用）：已知类型映射，其余只留 ascii。 */
    public static String taskSlug(String taskType) {
        String t = CaptureBlock.trim(taskType);
        if (t.contains("抓包")) return "capture";
        if (t.contains("APK") || t.contains("结构")) return "apk";
        if (t.contains("广告")) return "ad";
        String s = t.toLowerCase(Locale.US)
                .replaceAll("[^a-z0-9]+", "-")
                .replaceAll("^-+|-+$", "");
        return s.isEmpty() ? "task" : s;
    }

    public static boolean isWhitelisted(String name) {
        String n = name == null ? "" : name.trim();
        if (!WHITELIST.contains(n)) return false;
        String low = n.toLowerCase(Locale.US);
        for (String f : FORBIDDEN) if (low.contains(f)) return false;
        return true;
    }

    /**
     * 公开版文本打码（设计 §9 定版）：token/Cookie/API Key/密码赋值
     * （含 JSON 引号键、x-sign/x-sid、sk-、JWT、Bearer）、邮箱、手机号，
     * 以及私人域名/内网 IP 打码。候选广告等公开域名保留（分析证据，
     * 屏蔽建议靠它）；私人域名靠运行时传入的 privateHosts（桥由已配置
     * 服务器地址 host 派生，禁止硬编码私人域名进源码）+ 内网后缀/IP
     * 通用规则识别。个人版不调用（完整不脱敏）。
     */
    public static String scrubPublicText(String text) {
        return scrubPublicText(text, null);
    }

    public static String scrubPublicText(String text,
            Collection<String> privateHosts) {
        String s = CaptureBlock.nz(text);
        // Cookie 整行/整值先打码（多键值不漏后续 ; k=v）
        s = s.replaceAll("(?i)(\"?cookie\"?\\s*[:=]\\s*\"?)[^\\r\\n\"]+",
                "$1***");
        s = s.replaceAll("(?i)(bearer\\s+)[A-Za-z0-9._~+/=-]{8,}",
                "$1***");
        /* Authorization: Basic/Digest <凭证>：通用键值打码只吃掉
         * scheme 词、凭证留在后面，须整值打码（JSON 引号形同样）。 */
        s = s.replaceAll("(?i)(\"?authorization\"?\\s*[:=]\\s*\"?)"
                + "[^\\r\\n\"]+", "$1***");
        s = s.replaceAll("eyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{4,}"
                + "\\.[A-Za-z0-9_-]{4,}", "***.***.***");
        s = s.replaceAll("(?i)sk-[A-Za-z0-9_-]{8,}", "sk-***");
        s = s.replaceAll("(?i)([?&](?:access_token|refresh_token|client_secret|accessToken|refreshToken|clientSecret|token|api[-_]?key|apikey|password|passwd|secret|session|x-sign|x-sid|authorization|cookie)=)[^&\\s\"']+",
                "$1***");
        s = s.replaceAll("(?i)(cookie|authorization|x-sign|x-sid|access_token|refresh_token|client_secret|accessToken|refreshToken|clientSecret|token|"
                + "api[-_ ]?key|apikey|password|passwd|secret|session)"
                + "(\"?)"
                + "(\\s*[:=]\\s*)"
                + "(\"?)"
                + "[^\\s\"',;&]+",
                "$1$2$3$4***");
        s = s.replaceAll("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+"
                + "\\.[A-Za-z]{2,}", "***@***");
        s = s.replaceAll("(?<!\\d)1[3-9]\\d{9}(?!\\d)", "1**********");
        s = maskPrivateDomains(s, privateHosts);
        return s;
    }

    /** 私人域名/内网 IP 打码：公开候选域名不动。 */
    public static String maskPrivateDomains(String text,
            Collection<String> privateHosts) {
        String s = CaptureBlock.nz(text);
        if (privateHosts != null) for (String h : privateHosts) {
            String host = CaptureBlock.lower(CaptureBlock.trim(h));
            int colon = host.indexOf(':');
            if (colon > 0) host = host.substring(0, colon);
            if (host.isEmpty() || host.indexOf('.') < 0) continue;
            /* 左边界防 fake<host> 子串误伤公开域名，右边界防
             * <host>.evil.com 把前缀打码成 ***.private.evil.com。 */
            s = s.replaceAll("(?i)(?<![a-z0-9-])(?:[a-z0-9-]+\\.)*"
                    + java.util.regex.Pattern.quote(host)
                    + "(?![a-z0-9-])(?!\\.[a-z0-9-])(?::\\d+)?",
                    "***.private");
        }
        s = s.replaceAll("(?i)(?<![a-z0-9-])(?:[a-z0-9-]+\\.)+"
                + "(?:local|lan|home|internal|intranet|corp)"
                + "(?![a-z0-9-])(?!\\.[a-z0-9-])(?::\\d+)?",
                "***.private");
        s = s.replaceAll("(?i)\\blocalhost(?::\\d+)?\\b",
                "***.private");
        s = s.replaceAll("(?<![0-9.])(?:10\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}"
                + "|192\\.168\\.\\d{1,3}\\.\\d{1,3}"
                + "|172\\.(?:1[6-9]|2\\d|3[01])\\.\\d{1,3}\\.\\d{1,3}"
                + "|127\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3})"
                + "(?![0-9])(?!\\.[0-9])(?::\\d+)?",
                "***.***.***.***");
        return s;
    }

    /**
     * 打包（纯逻辑）：r 须已按构建口径解析（personalBuild 与 r.mode
     * 不一致直接拒绝，防公开版混入完整数据/个人版误脱敏）。
     * captureRaw 为当前抓包文件原文：个人版原样进包，公开版不进包
     * （改放脱敏 schema v1，原文不外发）。超 20MB 抛错明示降级。
     */
    public static BundleResult buildBundle(
            CaptureBlock.ImportResult r,
            CaptureBlock.CaptureFileRef ref, String captureRaw,
            String taskType, String taskText, String notes,
            boolean personalBuild, long nowMillis) throws Exception {
        return buildBundle(r, ref, captureRaw, taskType, taskText,
                notes, personalBuild, nowMillis, null);
    }

    public static BundleResult buildBundle(
            CaptureBlock.ImportResult r,
            CaptureBlock.CaptureFileRef ref, String captureRaw,
            String taskType, String taskText, String notes,
            boolean personalBuild, long nowMillis,
            Collection<String> privateHosts) throws Exception {
        if (r == null || r.entries.isEmpty())
            throw new IllegalArgumentException(
                    "还没有可打包的抓包：先导入抓包（本地优先），再生成资料包");
        String wantMode = CaptureBlock.modeForBuild(personalBuild);
        if (!wantMode.equals(r.mode))
            throw new IllegalArgumentException("抓包口径与构建变体不一致（"
                    + r.mode + " vs " + wantMode
                    + "），已拒绝打包，请重新导入后再试");
        if (personalBuild && (captureRaw == null
                || captureRaw.trim().isEmpty()))
            throw new IllegalArgumentException(
                    "当前抓包文件原文缺失，已拒绝打包（不拿摘要冒充原文）");
        BundleResult b = new BundleResult();
        b.taskType = CaptureBlock.trim(taskType).isEmpty()
                ? "抓包定位屏蔽" : CaptureBlock.trim(taskType);
        b.targetPackage = r.targetPackage;
        b.mode = wantMode;
        b.createdAtMillis = nowMillis;
        b.expiresAtMillis = nowMillis + EXPIRY_MILLIS;
        b.createdAt = iso(nowMillis);
        b.expiresAt = iso(b.expiresAtMillis);
        if (!personalBuild) {
            /* taskType 是用户自由输入，会进 title/note/manifest/
             * task.md：公开版先打码再拼各处，manifest 不再漏。 */
            String scrubbedType = scrubPublicText(b.taskType,
                    privateHosts);
            if (!scrubbedType.equals(b.taskType))
                b.warnings.add("公开版打包前已打码任务类型中的"
                        + "token/Cookie/邮箱/手机号/私人域名（构建锁定）");
            b.taskType = scrubbedType;
        }
        String ts = stamp(nowMillis);
        b.fileName = "bundle-" + taskSlug(b.taskType) + "-" + ts
                + "-" + nowMillis + ".zip";
        b.hubName = "bundle-" + ts + "-" + nowMillis + ".zip";
        b.title = "[bundle] "
                + (b.targetPackage.isEmpty() ? "(未定包名)"
                        : b.targetPackage)
                + " " + b.taskType;
        b.note = BUNDLE_TAG + " targetPackage=" + b.targetPackage
                + " taskType=" + b.taskType + " mode=" + b.mode
                + " expiresAt=" + b.expiresAt;

        String task = CaptureBlock.trim(taskText);
        if (task.isEmpty())
            task = "分析这份抓包：判定候选域名是广告/统计/主业务/不确定，"
                    + "给出屏蔽建议（域名规则/插件拦截/改包）与风险，"
                    + "主业务默认不屏蔽，防共用 CDN 误拦。";
        String notesText = CaptureBlock.trim(notes);
        if (!personalBuild) {
            String scrubbedTask = scrubPublicText(task, privateHosts);
            String scrubbedNotes = scrubPublicText(notesText, privateHosts);
            if (!scrubbedTask.equals(task)
                    || !scrubbedNotes.equals(notesText))
                b.warnings.add("公开版打包前已打码 task/notes 中的"
                        + "token/Cookie/邮箱/手机号/私人域名（构建锁定）");
            task = scrubbedTask;
            notesText = scrubbedNotes;
        }
        String taskMd = "# 资料包任务\n\n"
                + "- 任务类型：" + b.taskType + "\n"
                + "- 目标包名：" + (b.targetPackage.isEmpty()
                        ? "(未定)" : b.targetPackage)
                + (r.targetVersion.isEmpty() ? ""
                        : " 版本：" + r.targetVersion) + "\n"
                + "- 口径：" + (personalBuild
                        ? "个人版完整数据不脱敏" : "公开版脱敏（构建锁定）")
                + "\n"
                + "- 生成时间：" + b.createdAt
                + " 过期时间：" + b.expiresAt + "（24 小时）\n"
                + "\n## 任务说明\n\n" + task + "\n"
                + "\n## 输出格式（固定五段）\n\n"
                + "结论、证据（文件+位置）、置信度、建议动作、风险。\n"
                + "建议动作必须可预览（域名规则列影响面，插件列拦截点，"
                + "改包列改动位置）；只分析不执行，用户在工坊预览确认后"
                + "再做，确认后单条可回滚。\n";
        String summary = CaptureBlock.buildAiSummary(r, ref)
                + "\n\n" + CaptureBlock.captureStatsText(r, ref) + "\n";
        if (!personalBuild) summary = scrubPublicText(summary, privateHosts);
        b.summaryMd = "# 抓包本地聚合摘要\n\n" + summary;
        String captureJson = personalBuild ? captureRaw
                : scrubPublicText(
                        CaptureBlock.desensitizedSchemaJson(r),
                        privateHosts);
        if (!personalBuild) {
            String scrubbedTaskMd = scrubPublicText(taskMd, privateHosts);
            if (!scrubbedTaskMd.equals(taskMd)
                    && b.warnings.isEmpty())
                b.warnings.add("公开版打包前已打码 task/notes 中的"
                        + "token/Cookie/邮箱/手机号/私人域名（构建锁定）");
            taskMd = scrubbedTaskMd;
        }

        LinkedHashMap<String, byte[]> parts =
                new LinkedHashMap<String, byte[]>();
        parts.put("task.md", taskMd.getBytes(StandardCharsets.UTF_8));
        parts.put("capture.json",
                captureJson.getBytes(StandardCharsets.UTF_8));
        parts.put("capture_summary.md",
                b.summaryMd.getBytes(StandardCharsets.UTF_8));
        if (!notesText.isEmpty())
            parts.put("notes.md",
                    ("# 上下文备注\n\n" + notesText + "\n")
                            .getBytes(StandardCharsets.UTF_8));

        Map<String, Object> manifest = new LinkedHashMap<String, Object>();
        manifest.put("bundleVersion", BUNDLE_VERSION);
        manifest.put("taskType", b.taskType);
        manifest.put("targetPackage", b.targetPackage);
        manifest.put("targetVersion", r.targetVersion);
        manifest.put("mode", b.mode);
        manifest.put("createdAt", b.createdAt);
        manifest.put("expiresAt", b.expiresAt);
        manifest.put("createdAtMillis", b.createdAtMillis);
        manifest.put("expiresAtMillis", b.expiresAtMillis);
        manifest.put("entryCount", r.entries.size());
        manifest.put("captureFile", ref == null ? ""
                : personalBuild ? ref.relPath
                : scrubPublicText(ref.relPath, privateHosts));
        List<Object> fileList = new ArrayList<Object>();
        for (Map.Entry<String, byte[]> e : parts.entrySet()) {
            if (!isWhitelisted(e.getKey()))
                throw new IllegalStateException(
                        "白名单外文件拒绝进包：" + e.getKey());
            BundleFile bf = new BundleFile();
            bf.name = e.getKey();
            bf.size = e.getValue().length;
            bf.sha256 = CaptureBlock.sha256HexBytes(e.getValue());
            b.files.add(bf);
            Map<String, Object> fm = new LinkedHashMap<String, Object>();
            fm.put("name", bf.name);
            fm.put("size", bf.size);
            fm.put("sha256", bf.sha256);
            fileList.add(fm);
        }
        manifest.put("files", fileList);
        manifest.put("manifestNote",
                "files 不含 manifest.json 自身（自哈希不可能）；"
                + "整包 sha256 由固定提示词给出，先核整包再逐文件核。");
        b.manifestJson = CaptureBlock.Json.write(manifest);

        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ZipOutputStream zos = new ZipOutputStream(bos,
                StandardCharsets.UTF_8);
        // manifest.json 为包内第一文件（设计 §3），Agent 先读它
        writeEntry(zos, "manifest.json",
                b.manifestJson.getBytes(StandardCharsets.UTF_8),
                nowMillis);
        for (Map.Entry<String, byte[]> e : parts.entrySet())
            writeEntry(zos, e.getKey(), e.getValue(), nowMillis);
        zos.close();
        b.zipBytes = bos.toByteArray();
        if (b.zipBytes.length > MAX_BUNDLE_BYTES)
            throw new IllegalArgumentException("资料包过大（"
                    + b.zipBytes.length + " 字节，上限 "
                    + MAX_BUNDLE_BYTES + "）：已拒绝上传不截断；"
                    + "请缩小抓包范围拆包，或降级本地文件工具分析"
                    + "（capture_stats/search/get）");
        b.sha256 = CaptureBlock.sha256HexBytes(b.zipBytes);
        return b;
    }

    private static void writeEntry(ZipOutputStream zos, String name,
            byte[] data, long timeMillis) throws Exception {
        ZipEntry e = new ZipEntry(name);
        e.setTime(timeMillis);
        zos.putNextEntry(e);
        zos.write(data);
        zos.closeEntry();
    }

    /**
     * 验包（回下载核/Agent 侧模拟共用）：整包 sha（给了必核）、
     * manifest 第一文件、白名单、逐文件大小+sha256 与 manifest
     * 一致。任一不一致抛 IllegalArgumentException 明示，不继续。
     * 返回 manifest 解析结果。
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> verifyBundle(byte[] zipBytes,
            String expectedSha256) throws Exception {
        if (zipBytes == null || zipBytes.length == 0)
            throw new IllegalArgumentException("资料包为空，已停下不分析");
        String want = CaptureBlock.lower(expectedSha256);
        if (want.isEmpty())
            throw new IllegalArgumentException(
                    "未给期望 sha256，已拒绝验包（fail-closed）");
        {
            String got = CaptureBlock.sha256HexBytes(zipBytes);
            if (!want.equals(got))
                throw new IllegalArgumentException("资料包 sha256 不一致（期望 "
                        + want.substring(0, Math.min(16, want.length()))
                        + "…，实得 " + got.substring(0, 16)
                        + "…），已停下报告，不继续分析");
        }
        LinkedHashMap<String, byte[]> got =
                new LinkedHashMap<String, byte[]>();
        long totalUncompressed = 0;
        String first = null;
        ZipInputStream zis = new ZipInputStream(
                new ByteArrayInputStream(zipBytes),
                StandardCharsets.UTF_8);
        ZipEntry e;
        byte[] buf = new byte[65536];
        while ((e = zis.getNextEntry()) != null) {
            String name = e.getName();
            if (first == null) first = name;
            if (!isWhitelisted(name))
                throw new IllegalArgumentException(
                        "资料包含白名单外文件 " + name + "，已拒绝");
            if (got.containsKey(name))
                throw new IllegalArgumentException(
                        "资料包文件重复 " + name + "，已拒绝");
            ByteArrayOutputStream one = new ByteArrayOutputStream();
            int n;
            while ((n = zis.read(buf)) > 0) {
                if (one.size() + n > MAX_BUNDLE_BYTES
                        || totalUncompressed + n > MAX_BUNDLE_BYTES)
                    throw new IllegalArgumentException(
                            "资料包解压总量过大 " + name + "，已拒绝");
                totalUncompressed += n;
                one.write(buf, 0, n);
            }
            got.put(name, one.toByteArray());
        }
        zis.close();
        if (!"manifest.json".equals(first)
                || !got.containsKey("manifest.json"))
            throw new IllegalArgumentException(
                    "manifest.json 不是包内第一文件或缺失，已拒绝");
        for (String req : new String[]{"task.md", "capture.json",
                "capture_summary.md"})
            if (!got.containsKey(req))
                throw new IllegalArgumentException(
                        "资料包缺必需文件 " + req + "，已拒绝");
        Object mo = CaptureBlock.Json.parse(new String(
                got.get("manifest.json"), StandardCharsets.UTF_8));
        if (!(mo instanceof Map))
            throw new IllegalArgumentException("manifest.json 不是对象");
        Map<String, Object> manifest = (Map<String, Object>) mo;
        Object files = manifest.get("files");
        if (!(files instanceof List))
            throw new IllegalArgumentException("manifest 缺 files 清单");
        String mode = CaptureBlock.str(manifest.get("mode"));
        if (!"personal".equals(mode) && !"public".equals(mode))
            throw new IllegalArgumentException(
                    "manifest mode 不合法（" + mode + "），已拒绝");
        Object bv = manifest.get("bundleVersion");
        if (!(bv instanceof Number)
                || ((Number) bv).intValue() != BUNDLE_VERSION)
            throw new IllegalArgumentException(
                    "manifest bundleVersion 不支持（" + bv
                    + "，本版只认 " + BUNDLE_VERSION + "），已拒绝");
        List<String> listed = new ArrayList<String>();
        for (Object o : (List<Object>) files) {
            if (!(o instanceof Map))
                throw new IllegalArgumentException("manifest files 项不合法");
            Map<String, Object> fm = (Map<String, Object>) o;
            String name = CaptureBlock.str(fm.get("name"));
            if ("manifest.json".equals(name))
                throw new IllegalArgumentException(
                        "manifest files 不应列 manifest.json 自身"
                        + "（自哈希不可能），已拒绝");
            if (listed.contains(name))
                throw new IllegalArgumentException(
                        "manifest files 重复列名 " + name + "，已拒绝");
            listed.add(name);
            byte[] data = got.get(name);
            if (data == null)
                throw new IllegalArgumentException(
                        "manifest 列了但包内缺文件 " + name);
            long size = fm.get("size") instanceof Number
                    ? ((Number) fm.get("size")).longValue() : -1;
            if (size != data.length)
                throw new IllegalArgumentException("文件 " + name
                        + " 大小与 manifest 不一致（manifest " + size
                        + "，实得 " + data.length + "），已停下");
            String sha = CaptureBlock.lower(
                    CaptureBlock.str(fm.get("sha256")));
            if (!sha.equals(CaptureBlock.sha256HexBytes(data)))
                throw new IllegalArgumentException("文件 " + name
                        + " sha256 与 manifest 不一致，已停下不分析");
        }
        for (String name : got.keySet())
            if (!"manifest.json".equals(name) && !listed.contains(name))
                throw new IllegalArgumentException("包内文件 " + name
                        + " 不在 manifest 清单，已拒绝");
        return manifest;
    }

    /** 模板校验：缺 {url}/{sha256} 占位视为改坏，拒绝保存。 */
    public static void validatePromptTemplate(String template) {
        String t = CaptureBlock.nz(template);
        if (t.trim().isEmpty())
            throw new IllegalArgumentException(
                    "提示词模板为空，已拒绝保存（可恢复默认）");
        if (!t.contains("{url}") || !t.contains("{sha256}"))
            throw new IllegalArgumentException(
                    "提示词模板缺 {url} 或 {sha256} 占位，已拒绝保存"
                    + "（防改坏；可恢复默认模板）");
        for (String must : new String[]{"manifest.json", "只分析不执行",
                "不要编造"})
            if (!t.contains(must))
                throw new IllegalArgumentException(
                        "提示词模板缺安全条款「" + must
                        + "」，已拒绝保存（可恢复默认模板）");
    }

    public static String renderPrompt(String template, String url,
            String sha256, String taskType, String targetPackage) {
        String t = CaptureBlock.trim(template).isEmpty()
                ? DEFAULT_PROMPT_TEMPLATE : template;
        validatePromptTemplate(t);
        return t.replace("{url}", CaptureBlock.nz(url))
                .replace("{sha256}", CaptureBlock.nz(sha256))
                .replace("{task_type}", CaptureBlock.nz(taskType))
                .replace("{package}", targetPackage == null
                        || targetPackage.trim().isEmpty()
                        ? "(未定)" : targetPackage.trim());
    }

    /**
     * 对话发送文本：固定提示词 + 摘要，合计 ≤2000 字（设计 §13.2）。
     * 摘要放不下时截断并明示完整摘要在包内 capture_summary.md，
     * 绝不整包拼文字、绝不静默截断。
     */
    public static String buildConversationText(String prompt,
            String summaryMd) {
        String p = CaptureBlock.nz(prompt);
        String head = "\n\n【本地聚合摘要（完整版在资料包 capture_summary.md）】\n";
        String tail = "\n…摘要已截断（对话上限 " + CONVERSATION_MAX_CHARS
                + " 字），完整摘要与抓包原文在资料包内，下载后分段读。";
        if (p.length() > CONVERSATION_MAX_CHARS)
            throw new IllegalArgumentException(
                    "提示词本身 " + p.length() + " 字超过对话上限 "
                    + CONVERSATION_MAX_CHARS
                    + "，已拒绝生成（不静默截断链接/sha/安全条款；"
                    + "请缩短模板或恢复默认）");
        int budget = CONVERSATION_MAX_CHARS - p.length() - head.length();
        if (budget <= 0) return p;
        String s = CaptureBlock.nz(summaryMd);
        if (s.length() <= budget) return p + head + s;
        int keep = Math.max(0, budget - tail.length());
        if (keep > 0 && keep < s.length()
                && Character.isHighSurrogate(s.charAt(keep - 1)))
            keep--;
        return p + head + s.substring(0, keep) + tail;
    }

    /** 上传 URL：参数全编码；令牌不进 URL（走 header，可选）。 */
    public static String hubUploadUrl(String base, String name,
            String title, String author, String parent, String note) {
        String b = CaptureBlock.normalizeServerBase(base);
        if (b.isEmpty())
            throw new IllegalArgumentException(
                    "还没设置服务器地址：在抓包页填服务器地址并保存后再生成资料包"
                    + "（本地分析不受影响）");
        return b + "/api/upload?name=" + CaptureBlock.urlEncode(name)
                + "&title=" + CaptureBlock.urlEncode(title)
                + "&author=" + CaptureBlock.urlEncode(author)
                + "&parent=" + CaptureBlock.urlEncode(
                        CaptureBlock.nz(parent))
                + "&note=" + CaptureBlock.urlEncode(note);
    }

    /** 解析上传响应 {id,size,sha256,...}；缺 id/sha 抛错不假成功。 */
    public static CaptureBlock.HubItem parseUploadResponse(String json) {
        Object root;
        try { root = CaptureBlock.Json.parse(CaptureBlock.nz(json)); }
        catch (Exception e) {
            throw new IllegalArgumentException(
                    "上传响应不是合法 JSON：" + e.getMessage());
        }
        if (!(root instanceof Map))
            throw new IllegalArgumentException("上传响应格式不对");
        @SuppressWarnings("unchecked")
        Map<String, Object> m = (Map<String, Object>) root;
        Object inner = m.get("item");
        if (inner instanceof Map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> im = (Map<String, Object>) inner;
            m = im;
        }
        CaptureBlock.HubItem it = new CaptureBlock.HubItem();
        it.id = CaptureBlock.trim(CaptureBlock.str(m.get("id")));
        it.name = CaptureBlock.trim(CaptureBlock.str(m.get("name")));
        it.sha256 = CaptureBlock.lower(CaptureBlock.str(m.get("sha256")));
        it.title = CaptureBlock.str(m.get("title"));
        it.author = CaptureBlock.str(m.get("author"));
        it.note = CaptureBlock.str(m.get("note"));
        Object sz = m.get("size");
        it.size = sz instanceof Number ? ((Number) sz).longValue() : -1;
        if (!CaptureBlock.validHubItemId(it.id))
            throw new IllegalArgumentException(
                    "上传响应条目 id 不合法，未确认上传成功，不生成链接");
        if (it.sha256.length() != 64 || it.size < 0)
            throw new IllegalArgumentException(
                    "上传响应缺 sha256/size，未确认上传完整，不生成链接");
        return it;
    }

    /** 资料包条目标记判定（name bundle-*.zip + title [bundle] + tag）。 */
    public static boolean isBundleItem(CaptureBlock.HubItem it) {
        if (it == null) return false;
        String name = CaptureBlock.lower(it.name);
        return name.startsWith("bundle-") && name.endsWith(".zip")
                && CaptureBlock.trim(it.title).startsWith("[bundle]")
                && CaptureBlock.nz(it.note).contains(BUNDLE_TAG);
    }

    public static boolean isExpired(BundleRecord rec, long nowMillis) {
        return rec != null && nowMillis >= rec.expiresAtMillis
                && !"deleted-manual".equals(rec.status);
    }

    /**
     * 过期标记（设计 §5 MVP）：到期且未删的标记
     * expired-pending-manual-delete，返回本次新标记的条目；
     * hub 无删除接口时只标记+提示手动删，不假报已清理。
     */
    public static List<BundleRecord> markExpired(
            List<BundleRecord> records, long nowMillis) {
        List<BundleRecord> newly = new ArrayList<BundleRecord>();
        if (records == null) return newly;
        for (BundleRecord rec : records) {
            if (!"deleted-manual".equals(rec.status)
                    && !"expired-pending-manual-delete".equals(rec.status)
                    && rec.expiresAtMillis > 0
                    && nowMillis >= rec.expiresAtMillis) {
                rec.status = "expired-pending-manual-delete";
                newly.add(rec);
            }
        }
        return newly;
    }

    public static Map<String, Object> recordToMap(BundleRecord rec,
            long nowMillis) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("itemId", rec.itemId);
        m.put("url", rec.url);
        m.put("hubName", rec.hubName);
        m.put("title", rec.title);
        m.put("taskType", rec.taskType);
        m.put("targetPackage", rec.targetPackage);
        m.put("mode", rec.mode);
        m.put("sha256", rec.sha256);
        m.put("size", rec.size);
        m.put("createdAt", iso(rec.createdAtMillis));
        m.put("expiresAt", iso(rec.expiresAtMillis));
        m.put("status", rec.status);
        m.put("expired", isExpired(rec, nowMillis));
        return m;
    }

    /** 注册表上限 200：先丢 deleted-manual（已删无须再提示），
     *  再丢最旧 active，expired-pending 最后才丢（待手动删提示
     *  不能先被挤掉）。保序。 */
    public static List<BundleRecord> cappedRecords(
            List<BundleRecord> records) {
        List<BundleRecord> out = records == null
                ? new ArrayList<BundleRecord>()
                : new ArrayList<BundleRecord>(records);
        String[] dropOrder = {"deleted-manual", "active",
                "expired-pending-manual-delete"};
        for (String status : dropOrder) {
            int i = 0;
            while (out.size() > 200 && i < out.size()) {
                if (status.equals(out.get(i).status)) out.remove(i);
                else i++;
            }
        }
        while (out.size() > 200) out.remove(0);
        return out;
    }

    public static String recordsToJson(List<BundleRecord> records) {
        List<Object> arr = new ArrayList<Object>();
        List<BundleRecord> capped = cappedRecords(records);
        for (BundleRecord rec : capped) {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("itemId", rec.itemId);
            m.put("url", rec.url);
            m.put("hubName", rec.hubName);
            m.put("title", rec.title);
            m.put("taskType", rec.taskType);
            m.put("targetPackage", rec.targetPackage);
            m.put("mode", rec.mode);
            m.put("sha256", rec.sha256);
            m.put("size", rec.size);
            m.put("createdAtMillis", rec.createdAtMillis);
            m.put("expiresAtMillis", rec.expiresAtMillis);
            m.put("status", rec.status);
            arr.add(m);
        }
        Map<String, Object> root = new LinkedHashMap<String, Object>();
        root.put("bundleRecordsVersion", 1);
        root.put("records", arr);
        return CaptureBlock.Json.write(root);
    }

    /** 注册表解析：损坏抛错（桥接层备份后明示，绝不静默空表覆盖）。
     *  兼容本方旧格式 {bundles:[...cleanupMarked]} 迁移到三态。 */
    @SuppressWarnings("unchecked")
    public static List<BundleRecord> recordsFromJson(String json) {
        List<BundleRecord> out = new ArrayList<BundleRecord>();
        if (json == null || json.trim().isEmpty()) return out;
        Object root;
        try { root = CaptureBlock.Json.parse(json); }
        catch (Exception e) {
            throw new IllegalArgumentException(
                    "资料包注册表损坏：" + e.getMessage());
        }
        if (!(root instanceof Map))
            throw new IllegalArgumentException("资料包注册表格式不对");
        Map<String, Object> rootMap = (Map<String, Object>) root;
        Object arr = rootMap.get("records");
        boolean legacy = false;
        if (!(arr instanceof List)) {
            arr = rootMap.get("bundles");
            legacy = arr instanceof List;
        }
        if (!(arr instanceof List))
            throw new IllegalArgumentException("资料包注册表缺 records");
        java.util.Set<String> seen = new java.util.HashSet<String>();
        for (Object o : (List<Object>) arr) {
            if (!(o instanceof Map))
                throw new IllegalArgumentException(
                        "资料包注册表条目格式不对");
            Map<String, Object> m = (Map<String, Object>) o;
            BundleRecord rec = new BundleRecord();
            rec.itemId = CaptureBlock.str(m.get("itemId"));
            rec.url = CaptureBlock.str(m.get("url"));
            rec.hubName = CaptureBlock.str(m.get("hubName"));
            rec.title = CaptureBlock.str(m.get("title"));
            rec.taskType = CaptureBlock.str(m.get("taskType"));
            rec.targetPackage = CaptureBlock.str(m.get("targetPackage"));
            rec.mode = CaptureBlock.str(m.get("mode"));
            rec.sha256 = CaptureBlock.str(m.get("sha256"));
            rec.size = m.get("size") instanceof Number
                    ? ((Number) m.get("size")).longValue() : 0;
            rec.createdAtMillis = m.get("createdAtMillis") instanceof Number
                    ? ((Number) m.get("createdAtMillis")).longValue()
                    : m.get("createdAtMs") instanceof Number
                        ? ((Number) m.get("createdAtMs")).longValue() : 0;
            rec.expiresAtMillis = m.get("expiresAtMillis") instanceof Number
                    ? ((Number) m.get("expiresAtMillis")).longValue()
                    : m.get("expiresAtMs") instanceof Number
                        ? ((Number) m.get("expiresAtMs")).longValue() : 0;
            rec.status = CaptureBlock.str(m.get("status"));
            if (legacy && Boolean.TRUE.equals(m.get("cleanupMarked")))
                rec.status = "expired-pending-manual-delete";
            if (rec.status.isEmpty()) rec.status = "active";
            if (rec.itemId.isEmpty())
                throw new IllegalArgumentException(
                        "资料包注册表条目缺 itemId");
            if (!seen.add(rec.itemId)) continue;
            out.add(rec);
        }
        return out;
    }

}
