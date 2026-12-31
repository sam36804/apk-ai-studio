package com.lvmancang.apkaistudio;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * 抓包定位屏蔽（方案 C，v5.3.3/code128：资料包临时下载分析，
 * 本地优先链接可选，见 BundleBlock；v5.3.2 文件工具查询+令牌可选；
 * 基线 v5.3.1/code126 合并版 Eva v5.2.0 主干
 * dexlib2/jadx/DexKit/AI 工具分组 + Sam 抓包 MVP/服务器拉取，
 * 并修 Eva 复核 6 条 P1）。
 *
 * 纯逻辑、无 Android 依赖、Java 8 语法，桌面可测。自带最小 JSON 解析/写出，
 * 不用 org.json（桌面 android.jar 里是 stub）。
 *
 * 定位口径：DexIndex 字符串池搜索 + const-string xref 落类/方法为基础，
 * 桥接层再接主干 DexKit find_usage 与 jadx 方法上下文确认（能接多少接
 * 多少，native/堆/大包不可用时明示降级，不假装已确认）。字符串命中
 * 不等于请求构造点命中。置信度：高=域名/URL 原文命中且 const-string
 * xref 落到具体方法；中=url 含域名落方法/原文只在字符串池/路径碎片/
 * 广告 SDK 特征命中；低=搜不到（明示降级域名规则）。SDK 特征命中只算
 * 中，不能单独支撑改包；抓包流程不自动执行改包，只给说明（改包走
 * 工坊 smali_patch backend=dexlib2 人工确认）。
 *
 * 导入 schema v1（版本化 JSON）：
 * {
 *   "schemaVersion": 1,
 *   "source": "proxypin", "capturedAt": "2026-12-28T10:00:00+08:00",
 *   "targetPackage": "com.example.app", "targetVersion": "1.2.3",
 *   "sensitive": true,
 *   "sha256": "<entries 数组规范化 JSON 的 sha256 hex，可选，带了必校验>",
 *   "entries": [{"url":"https://ads.example.com/ad?id=1","host":"ads.example.com",
 *     "path":"/ad","method":"GET","status":200,"count":3,
 *     "headerNames":["Host","User-Agent"],
 *     "requestHeaders":{...},"requestBody":"...","responseBody":"..."}]
 * }
 * 规范化 JSON = 键排序、紧凑分隔、数字整数化后的 UTF-8 文本。
 * 另兼容 HAR（log.entries[].request/response）。
 *
 * 隐私口径绑构建变体（P1-1）：个人版由盲注入标记锁定 personal（完整
 * URL/请求头值/正文保留，AI 工具返回完整字段），公开版锁定 public
 * （脱敏字段），页面与桥参数都不能切换。
 * v5.3.2 文件形态：抓包 JSON 存抓包工作区 captures/capture-<时间>.json，
 * 对话只带 ≤约2000字摘要+文件引用，AI 用 capture_stats/search/get
 * 只读查询当前文件（本地去噪：URL 解码/埋点折叠/重复合并，不改原文件）。
 * 个人版落盘原样（schema v1/HAR 原文）；公开版落盘脱敏 schema v1
 * （无头值/正文/query，路径模板化），完整原文不落盘，口径不回退。
 * 导入摘要（import.json）仍剥离 sample 完整值（P1-3）。
 */
public final class CaptureBlock {
    private CaptureBlock() {}

    public static final int SCHEMA_VERSION = 1;
    public static final int MAX_ENTRIES = 5000;
    public static final int MAX_INPUT_CHARS = 8 * 1024 * 1024;
    public static final String MODE_PERSONAL = "personal";
    public static final String MODE_PUBLIC = "public";
    /** 正文会话内保留上限（P1-2）：单条与全导入总量，超限截断明示。 */
    public static final int MAX_BODY_CHARS_PER_ENTRY = 16384;
    public static final int MAX_BODY_TOTAL_CHARS = 512 * 1024;

    /** P1-1：口径由构建变体锁定，请求参数一律忽略（公开版拿不到个人版）。 */
    public static String modeForBuild(boolean personalBuild) {
        return personalBuild ? MODE_PERSONAL : MODE_PUBLIC;
    }
    public static String resolveMode(boolean personalBuild,
            String requestedIgnored) {
        return modeForBuild(personalBuild);
    }

    // ---------------------------------------------------------------- 模型

    public static class Entry {
        /** 文件内有效条目序号（1 起，search/get 共用同一编号）。 */
        public int id = 0;
        public String url = "", host = "", path = "", method = "GET";
        /** 条目时间原文（startedDateTime/time/timestamp，无则空）。 */
        public String time = "";
        public int status = 0, count = 1;
        public List<String> headerNames = new ArrayList<String>();
        /** personal 模式保留的请求头值（public 模式为空）。 */
        public Map<String, String> headerValues =
                new LinkedHashMap<String, String>();
        /** personal 模式保留的响应头值（public 模式为空）。 */
        public Map<String, String> responseHeaderValues =
                new LinkedHashMap<String, String>();
        public boolean hasBody = false;
        /** 正文会话内真存（P1-2，封顶截断）；public 口径导入即剥离。 */
        public String requestBody = "", responseBody = "";
        public boolean bodyTruncated = false;
        public boolean sensitive = false;
        /** v5.8.0 网络报告字段：未知=-1/空，绝不臆造 0。 */
        public long durationMs = -1, responseSize = -1;
        public String mimeType = "", redirectUrl = "";
    }

    public static class Candidate {
        public String host = "";
        public int count = 0, entryCount = 0;
        public Set<String> methods = new LinkedHashSet<String>();
        public Set<Integer> statuses = new LinkedHashSet<Integer>();
        public Set<String> pathTemplates = new LinkedHashSet<String>();
        public Set<String> headerNames = new LinkedHashSet<String>();
        public String sampleUrl = "", samplePath = "";
        /** ad / stats / main / unknown */
        public String category = "unknown";
        public String categoryLabel = "不确定";
        public List<String> reasons = new ArrayList<String>();
        /** 主业务默认不进屏蔽候选。 */
        public boolean blockCandidate = true;
        public boolean sharedCdn = false;
    }

    public static class ImportResult {
        public String format = "";          // schema / har
        public int schemaVersion = 0;
        public String source = "", capturedAt = "";
        public String targetPackage = "", targetVersion = "";
        public boolean sensitive = false;
        public String mode = MODE_PERSONAL;
        public String entriesSha256 = "";
        public boolean hashVerified = false;
        public List<Entry> entries = new ArrayList<Entry>();
        public List<Candidate> candidates = new ArrayList<Candidate>();
        public List<String> warnings = new ArrayList<String>();
        public int strippedHeaderValues = 0, strippedBodies = 0;
        public boolean personalBuild = false;
        public int bodyCharsKept = 0, bodiesTruncated = 0;
    }

    public static class Evidence {
        /** exact-host / url-contains-host / pool-only / path-fragment / sdk-feature / none */
        public String type = "";
        public String matched = "";         // 命中的字符串/特征
        public String location = "";        // dex/类/方法/pc 或字符串池/类描述符
        public String cls = "", method = "", signature = "";
        public boolean unique = false;
        public String attribution = "";     // 包名归属依据
        /** high / medium / low */
        public String confidence = "low";
    }

    public static class LocateResult {
        public String host = "";
        public String confidence = "low";
        public String confidenceLabel = "低";
        public List<Evidence> evidence = new ArrayList<Evidence>();
        public List<String> notes = new ArrayList<String>();
        public int stringHitsTotal = 0, stringHitsShown = 0;
        public int distinctMethods = 0;
        public boolean truncated = false;
        public Evidence best;               // 可生成插件方案的最佳证据（可空）
        /** DexKit find_usage / jadx 上下文确认摘要（桥接层填，降级明示）。 */
        public String dexkitSummary = "", jadxSummary = "";
    }

    public static class SdkFeature {
        public final String name, prefix, source;
        SdkFeature(String n, String p, String s) {
            name = n; prefix = p; source = s;
        }
    }

    /**
     * 广告 SDK 特征库（数据驱动常量表，独立版本化口径：改表须 bump 版本）。
     * 只收公开包名前缀；命中只算中置信，不能单独支撑改包。
     */
    public static final int SDK_FEATURE_VERSION = 1;
    public static final List<SdkFeature> SDK_FEATURES =
            Collections.unmodifiableList(new ArrayList<SdkFeature>() {{
        add(new SdkFeature("穿山甲/Pangle", "com.bytedance.sdk.openadsdk",
                "公开 SDK 包名前缀（集成文档常见标识）"));
        add(new SdkFeature("穿山甲聚合", "com.bytedance.msdk",
                "公开 SDK 包名前缀（集成文档常见标识）"));
        add(new SdkFeature("优量汇", "com.qq.e.ads",
                "公开 SDK 包名前缀（集成文档常见标识）"));
        add(new SdkFeature("AdMob", "com.google.android.gms.ads",
                "公开 SDK 包名前缀（集成文档常见标识）"));
        add(new SdkFeature("快手广告", "com.kwad.sdk",
                "公开 SDK 包名前缀（集成文档常见标识）"));
        add(new SdkFeature("百度联盟", "com.baidu.mobads",
                "公开 SDK 包名前缀（集成文档常见标识）"));
        add(new SdkFeature("Mintegral", "com.mbridge.msdk",
                "公开 SDK 包名前缀（集成文档常见标识）"));
        add(new SdkFeature("Unity Ads", "com.unity3d.ads",
                "公开 SDK 包名前缀（集成文档常见标识）"));
        add(new SdkFeature("AppLovin", "com.applovin",
                "公开 SDK 包名前缀（集成文档常见标识）"));
        add(new SdkFeature("ironSource", "com.ironsource",
                "公开 SDK 包名前缀（集成文档常见标识）"));
        add(new SdkFeature("Vungle", "com.vungle",
                "公开 SDK 包名前缀（集成文档常见标识）"));
        add(new SdkFeature("Sigmob", "com.sigmob.sdk",
                "公开 SDK 包名前缀（集成文档常见标识）"));
    }});

    // ---------------------------------------------------------------- 导入

    /** P1-1 桥接入口：口径只看构建变体，页面传什么都不算数。 */
    public static ImportResult importCaptureForBuild(String text,
            boolean personalBuild, String pkgOverride, String verOverride) {
        ImportResult r = importCapture(text, modeForBuild(personalBuild),
                pkgOverride, verOverride);
        r.personalBuild = personalBuild;
        return r;
    }

    /** 工具查询解析：正文不走会话总量封顶（尾部条目 get 取全），
     *  口径仍绑构建变体（public 照样剥离）。 */
    public static ImportResult importCaptureForQuery(String text,
            boolean personalBuild, String pkgOverride, String verOverride) {
        ImportResult r = importCaptureInternal(text,
                modeForBuild(personalBuild), pkgOverride, verOverride, true);
        r.personalBuild = personalBuild;
        return r;
    }

    public static ImportResult importCapture(String text, String mode,
            String pkgOverride, String verOverride) {
        return importCaptureInternal(text, mode, pkgOverride, verOverride,
                false);
    }

    private static ImportResult importCaptureInternal(String text,
            String mode, String pkgOverride, String verOverride,
            boolean fullBodies) {
        if (text == null || text.trim().isEmpty())
            throw new IllegalArgumentException("导入内容为空");
        if (text.length() > MAX_INPUT_CHARS)
            throw new IllegalArgumentException("导入内容过大（" + text.length()
                    + " 字，上限 " + MAX_INPUT_CHARS + "），已拒绝未截断");
        Object rootObj = Json.parse(text);
        if (!(rootObj instanceof Map))
            throw new IllegalArgumentException("导入 JSON 根须为对象");
        @SuppressWarnings("unchecked")
        Map<String, Object> root = (Map<String, Object>) rootObj;
        ImportResult r = new ImportResult();
        r.mode = MODE_PUBLIC.equals(mode) ? MODE_PUBLIC : MODE_PERSONAL;
        if (root.containsKey("log") && root.get("log") instanceof Map) {
            importHar(root, r);
        } else {
            importSchema(root, r);
        }
        String pkg = trim(pkgOverride), ver = trim(verOverride);
        if (!pkg.isEmpty()) {
            if (!r.targetPackage.isEmpty() && !pkg.equals(r.targetPackage))
                r.warnings.add("导入文件目标包名 " + r.targetPackage
                        + " 与页面填写 " + pkg + " 不一致，已按页面填写为准，请核对");
            r.targetPackage = pkg;
        }
        if (!ver.isEmpty()) {
            if (!r.targetVersion.isEmpty() && !ver.equals(r.targetVersion))
                r.warnings.add("导入文件目标版本 " + r.targetVersion
                        + " 与页面填写 " + ver + " 不一致，已按页面填写为准；"
                        + "版本不一致时定位结果可能失效");
            r.targetVersion = ver;
        }
        if (r.targetPackage.isEmpty())
            r.warnings.add("未确定目标包名：域名规则可用，插件方案与版本绑定"
                    + "需先填目标包名");
        if (r.entries.isEmpty())
            throw new IllegalArgumentException("导入 entries 为空，没有可分析的请求");
        if (r.entries.size() > MAX_ENTRIES)
            throw new IllegalArgumentException("entries 过多（" + r.entries.size()
                    + "，上限 " + MAX_ENTRIES + "），已拒绝未截断，请缩小抓包范围");
        for (int i = 0; i < r.entries.size(); i++)
            r.entries.get(i).id = i + 1;
        applyMode(r, fullBodies);
        r.candidates = aggregate(r.entries, r.targetPackage);
        return r;
    }

    private static void importSchema(Map<String, Object> root,
            ImportResult r) {
        Object sv = root.get("schemaVersion");
        if (sv == null)
            throw new IllegalArgumentException(
                    "缺 schemaVersion：不是版本化抓包 JSON（HAR 请确认含 log.entries）");
        int v = schemaVersionOf(sv);
        if (v != SCHEMA_VERSION)
            throw new IllegalArgumentException("schemaVersion=" + sv
                    + " 不支持：本版只支持 " + SCHEMA_VERSION
                    + "，请升级/降级导出方后重试，未导入");
        r.format = "schema";
        r.schemaVersion = v;
        r.source = str(root.get("source"));
        r.capturedAt = str(root.get("capturedAt"));
        r.targetPackage = str(root.get("targetPackage"));
        r.targetVersion = str(root.get("targetVersion"));
        r.sensitive = bool(root.get("sensitive"));
        Object entriesObj = root.get("entries");
        if (!(entriesObj instanceof List))
            throw new IllegalArgumentException("entries 须为数组");
        List<?> rawEntries = (List<?>) entriesObj;
        r.entriesSha256 = sha256Hex(Json.canonical(rawEntries));
        String declared = str(root.get("sha256"));
        if (declared.isEmpty()) declared = str(root.get("digest"));
        if (!declared.isEmpty()) {
            if (!declared.equalsIgnoreCase(r.entriesSha256))
                throw new IllegalArgumentException("摘要哈希不一致：文件声明 "
                        + declared + "，实算 entries 规范化 sha256 "
                        + r.entriesSha256 + "，已拒绝导入（文件可能被改动或"
                        + "导出方哈希口径不同）");
            r.hashVerified = true;
        } else {
            r.warnings.add("导入文件未带 sha256 摘要，未做完整性校验");
        }
        int skippedSchema = 0;
        for (Object o : rawEntries) {
            if (!(o instanceof Map)) { skippedSchema++; continue; }
            @SuppressWarnings("unchecked")
            Map<String, Object> e = (Map<String, Object>) o;
            Entry en = new Entry();
            en.url = str(e.get("url"));
            en.host = lower(str(e.get("host")));
            en.path = str(e.get("path"));
            en.method = upper(str(e.get("method")), "GET");
            en.status = intOf(e.get("status"), 0);
            en.count = Math.max(1, intOf(e.get("count"), 1));
            en.sensitive = bool(e.get("sensitive"));
            en.durationMs = longOf(e.get("durationMs"), longOf(e.get("timeMs"), longOf(e.get("elapsedMs"), -1)));
            en.responseSize = longOf(e.get("responseSize"), longOf(e.get("size"), -1));
            en.mimeType = str(e.get("mimeType")); if(en.mimeType.isEmpty()) en.mimeType=str(e.get("contentType"));
            en.redirectUrl = str(e.get("redirectUrl")); if(en.redirectUrl.isEmpty()) en.redirectUrl=str(e.get("redirectURL"));
            Object hn = e.get("headerNames");
            if (hn instanceof List)
                for (Object h : (List<?>) hn) en.headerNames.add(str(h));
            Object rh = e.get("requestHeaders");
            if (rh instanceof Map) {
                for (Map.Entry<?, ?> kv : ((Map<?, ?>) rh).entrySet()) {
                    String k = String.valueOf(kv.getKey());
                    if (!en.headerNames.contains(k)) en.headerNames.add(k);
                    en.headerValues.put(k, str(kv.getValue()));
                }
            }
            en.time = str(e.get("startedDateTime"));
            if (en.time.isEmpty()) en.time = str(e.get("time"));
            if (en.time.isEmpty()) en.time = str(e.get("timestamp"));
            Object resh = e.get("responseHeaders");
            if (resh instanceof Map)
                for (Map.Entry<?, ?> kv : ((Map<?, ?>) resh).entrySet())
                    en.responseHeaderValues.put(
                            String.valueOf(kv.getKey()), str(kv.getValue()));
            en.requestBody = str(e.get("requestBody"));
            en.responseBody = str(e.get("responseBody"));
            en.hasBody = !en.requestBody.isEmpty()
                    || !en.responseBody.isEmpty()
                    || e.containsKey("requestBody")
                    || e.containsKey("responseBody");
            finishEntry(en);
            if (!en.host.isEmpty()) r.entries.add(en);
            else skippedSchema++;
        }
        if (skippedSchema > 0)
            r.warnings.add("导入时跳过 " + skippedSchema
                    + " 条无效条目（非对象或无域名），候选计数不含这部分");
    }

    private static void importHar(Map<String, Object> root, ImportResult r) {
        @SuppressWarnings("unchecked")
        Map<String, Object> log = (Map<String, Object>) root.get("log");
        Object entriesObj = log.get("entries");
        if (!(entriesObj instanceof List))
            throw new IllegalArgumentException("HAR 缺 log.entries 数组");
        r.format = "har";
        r.schemaVersion = 0;
        Object creator = log.get("creator");
        if (creator instanceof Map)
            r.source = "HAR/" + str(((Map<?, ?>) creator).get("name"));
        else r.source = "HAR";
        r.targetPackage = str(log.get("_targetPackage"));
        if (r.targetPackage.isEmpty())
            r.targetPackage = str(root.get("_targetPackage"));
        r.targetVersion = str(log.get("_targetVersion"));
        List<?> rawEntries = (List<?>) entriesObj;
        r.entriesSha256 = sha256Hex(Json.canonical(rawEntries));
        r.warnings.add("HAR 导入：无 schema 版本与摘要哈希字段，未做完整性校验");
        int skippedHar = 0;
        for (Object o : rawEntries) {
            if (!(o instanceof Map)) { skippedHar++; continue; }
            @SuppressWarnings("unchecked")
            Map<String, Object> e = (Map<String, Object>) o;
            Entry en = new Entry();
            en.time = str(e.get("startedDateTime"));
            if (r.capturedAt.isEmpty()) r.capturedAt = en.time;
            Object req = e.get("request"), resp = e.get("response");
            if (req instanceof Map) {
                Map<?, ?> q = (Map<?, ?>) req;
                en.method = upper(str(q.get("method")), "GET");
                en.url = str(q.get("url"));
                Object hs = q.get("headers");
                if (hs instanceof List) for (Object h : (List<?>) hs) {
                    if (h instanceof Map) {
                        String k = str(((Map<?, ?>) h).get("name"));
                        if (!k.isEmpty()) {
                            en.headerNames.add(k);
                            en.headerValues.put(k,
                                    str(((Map<?, ?>) h).get("value")));
                        }
                    }
                }
                Object pd = q.get("postData");
                if (pd instanceof Map) {
                    en.requestBody = harBodyText((Map<?, ?>) pd);
                    if (!en.requestBody.isEmpty()) en.hasBody = true;
                }
            }
            if (resp instanceof Map) {
                Map<?, ?> s = (Map<?, ?>) resp;
                en.status = intOf(s.get("status"), 0);
                en.redirectUrl = str(s.get("redirectURL"));
                Object rhs = s.get("headers");
                if (rhs instanceof List) for (Object h : (List<?>) rhs) {
                    if (h instanceof Map) {
                        String k = str(((Map<?, ?>) h).get("name"));
                        if (!k.isEmpty()) en.responseHeaderValues.put(k,
                                str(((Map<?, ?>) h).get("value")));
                    }
                }
                Object content = s.get("content");
                if (content instanceof Map) {
                    en.responseBody = harBodyText((Map<?, ?>) content);
                    if (!en.responseBody.isEmpty()) en.hasBody = true;
                }
            }
            en.durationMs = longOf(e.get("time"), -1);
            Object content2 = resp instanceof Map ? ((Map<?,?>)resp).get("content") : null;
            if (content2 instanceof Map) { Map<?,?> c=(Map<?,?>)content2;
                en.responseSize = longOf(c.get("size"), -1); en.mimeType = str(c.get("mimeType")); }
            if (en.redirectUrl.isEmpty()) for (Map.Entry<String,String> kv: en.responseHeaderValues.entrySet())
                if (kv.getKey().equalsIgnoreCase("location")) en.redirectUrl = kv.getValue();
            finishEntry(en);
            if (!en.host.isEmpty()) r.entries.add(en);
            else skippedHar++;
        }
        if (skippedHar > 0)
            r.warnings.add("HAR 导入时跳过 " + skippedHar
                    + " 条无效条目（非对象或无域名），候选计数不含这部分");
    }

    /** HAR 正文：text 直取；encoding=base64 时解码 UTF-8，解不了明示不冒充。 */
    static String harBodyText(Map<?, ?> m) {
        String text = str(m.get("text"));
        if (text.isEmpty()) return "";
        if ("base64".equalsIgnoreCase(str(m.get("encoding")))) {
            try {
                byte[] raw = java.util.Base64.getMimeDecoder()
                        .decode(text);
                return new String(raw, StandardCharsets.UTF_8);
            } catch (Exception e) {
                return "[base64 正文解码失败，未保留原文，编码长 "
                        + text.length() + " 字]";
            }
        }
        return text;
    }

    private static void finishEntry(Entry en) {
        if ((en.host.isEmpty() || en.path.isEmpty()) && !en.url.isEmpty()) {
            String[] hp = splitUrl(en.url);
            if (en.host.isEmpty()) en.host = hp[0];
            if (en.path.isEmpty()) en.path = hp[1];
        }
        /* host 字段可能是完整 URL/带端口/尾点（导出方口径不一）：
         * 统一剥 scheme/userinfo/路径/端口/尾点，否则 "https" 会被
         * 当域名聚合、定位与域名规则全错位。 */
        en.host = normalizeHost(en.host);
        if (en.host.isEmpty() && !en.url.isEmpty())
            en.host = normalizeHost(splitUrl(en.url)[0]);
        if (en.path.isEmpty()) en.path = "/";
        for (String h : en.headerNames) {
            String lh = lower(h);
            if (lh.equals("authorization") || lh.equals("cookie")
                    || lh.equals("x-api-key") || lh.contains("token"))
                en.sensitive = true;
        }
    }

    static String normalizeHost(String raw) {
        String h = lower(raw);
        int scheme = h.indexOf("://");
        if (scheme >= 0) h = h.substring(scheme + 3);
        int slash = h.indexOf('/');
        if (slash >= 0) h = h.substring(0, slash);
        int at = h.lastIndexOf('@');
        if (at >= 0) h = h.substring(at + 1);
        int colon = h.indexOf(':');
        if (colon > 0) h = h.substring(0, colon);
        while (h.endsWith(".")) h = h.substring(0, h.length() - 1);
        return h.trim();
    }

    /** public 脱敏剥离 / personal 正文会话内封顶真存（P1-2）。 */
    private static void applyMode(ImportResult r, boolean fullBodies) {
        boolean anySensitive = r.sensitive;
        for (Entry e : r.entries) if (e.sensitive) anySensitive = true;
        r.sensitive = anySensitive;
        if (MODE_PUBLIC.equals(r.mode)) {
            for (Entry e : r.entries) {
                r.strippedHeaderValues += e.headerValues.size()
                        + e.responseHeaderValues.size();
                e.headerValues.clear();
                e.responseHeaderValues.clear();
                if (e.hasBody) r.strippedBodies++;
                e.hasBody = false;
                e.requestBody = ""; e.responseBody = "";
                e.path = pathTemplate(e.path);
                e.url = "https://" + e.host + e.path;
            }
            r.warnings.add("公开版脱敏口径（构建变体锁定）：已去掉请求头值 "
                    + r.strippedHeaderValues + " 个、正文 " + r.strippedBodies
                    + " 条，路径已模板化、query 已去掉；只保留域名/路径模板/"
                    + "方法/状态码/次数/请求头名，页面无个人版选项");
        } else {
            int budget = fullBodies ? Integer.MAX_VALUE
                    : MAX_BODY_TOTAL_CHARS;
            for (Entry e : r.entries) {
                String[] bodies = {e.requestBody, e.responseBody};
                for (int i = 0; i < bodies.length; i++) {
                    String b = bodies[i] == null ? "" : bodies[i];
                    int cap = fullBodies ? Integer.MAX_VALUE
                            : Math.min(MAX_BODY_CHARS_PER_ENTRY,
                                    Math.max(0, budget));
                    if (b.length() > cap) {
                        b = b.substring(0, cap);
                        e.bodyTruncated = true;
                    }
                    budget -= b.length();
                    r.bodyCharsKept += b.length();
                    bodies[i] = b;
                }
                e.requestBody = bodies[0]; e.responseBody = bodies[1];
                if (e.bodyTruncated) r.bodiesTruncated++;
            }
            if (!fullBodies) r.warnings.add(
                    "个人版口径（盲注入标记锁定）：完整数据不脱敏，"
                    + "抓包原文存抓包工作区文件，对话只带摘要，AI 用 "
                    + "capture_search/capture_get 按需查完整字段"
                    + "（正文会话内共 " + r.bodyCharsKept + " 字"
                    + (r.bodiesTruncated > 0
                        ? "，会话副本截断 " + r.bodiesTruncated
                            + " 条，文件原文不截断" : "")
                    + "）；导入摘要只存脱敏 sample");
        }
        if (r.sensitive)
            r.warnings.add("本导入标记为敏感（含凭证类请求头或导出方标记），"
                    + "敏感标记已随导入记录保存");
    }

    // ---------------------------------------------------------------- 聚合分类

    private static final String[] AD_KEYS = {
        "ad", "ads", "adx", "adservice", "adserver", "advert", "advertising",
        "splash", "reward", "banner", "interstitial", "pangle", "openadsdk",
        "mobads", "admob", "adsdk", "adrequest", "getad", "adload"
    };
    private static final String[] STATS_KEYS = {
        "analytics", "tracking", "track", "stat", "stats", "statistics",
        "log", "logger", "report", "beacon", "push", "umeng", "talkingdata",
        "sensors", "sensorsdata", "bugly",
        "crash", "telemetry", "metrics", "collect"
    };
    private static final String[] CDN_SUFFIXES = {
        "cloudfront.net", "akamaihd.net", "akamaized.net", "aliyuncs.com",
        "qiniucdn.com", "bcebos.com", "myqcloud.com", "cdn77.org",
        "fastly.net", "cloudflare", "jsdelivr.net", "unpkg.com"
    };

    public static List<Candidate> aggregate(List<Entry> entries,
            String targetPackage) {
        Map<String, Candidate> byHost = new LinkedHashMap<String, Candidate>();
        for (Entry e : entries) {
            Candidate c = byHost.get(e.host);
            if (c == null) {
                c = new Candidate();
                c.host = e.host;
                c.sampleUrl = e.url;
                c.samplePath = e.path;
                byHost.put(e.host, c);
            }
            c.count += e.count;
            c.entryCount++;
            c.methods.add(e.method);
            if (e.status > 0) c.statuses.add(e.status);
            c.pathTemplates.add(pathTemplate(e.path));
            c.headerNames.addAll(e.headerNames);
        }
        List<Candidate> out = new ArrayList<Candidate>(byHost.values());
        for (Candidate c : out) classify(c, targetPackage);
        Collections.sort(out, new Comparator<Candidate>() {
            public int compare(Candidate a, Candidate b) {
                int ra = categoryRank(a.category), rb = categoryRank(b.category);
                if (ra != rb) return ra - rb;
                return b.count - a.count;
            }
        });
        return out;
    }

    private static int categoryRank(String cat) {
        if ("ad".equals(cat)) return 0;
        if ("stats".equals(cat)) return 1;
        if ("unknown".equals(cat)) return 2;
        return 3;
    }

    static void classify(Candidate c, String targetPackage) {
        String host = c.host;
        StringBuilder pathSb = new StringBuilder();
        for (String p : c.pathTemplates) pathSb.append(' ').append(p);
        String hay = host + pathSb.toString().toLowerCase(Locale.US);
        List<String> adHit = keyHits(hay, AD_KEYS);
        List<String> statsHit = keyHits(hay, STATS_KEYS);
        for (String suf : CDN_SUFFIXES)
            if (host.equals(suf) || host.endsWith("." + suf)
                    || hasCdnToken(host)) {
                c.sharedCdn = true;
                break;
            }
        String brand = brandToken(targetPackage);
        /* 品牌词须落在域名标签边界（标签相等或以品牌开头），
         * fake<brand>.com 这类子串冒充不算主业务证据。 */
        boolean brandInHost = false;
        if (!brand.isEmpty())
            for (String lab : host.split("\\."))
                if (lab.equals(brand) || lab.startsWith(brand + "-")
                        || lab.startsWith(brand + "cdn"))
                    brandInHost = true;
        if (!adHit.isEmpty()) {
            c.category = "ad"; c.categoryLabel = "疑似广告";
            c.reasons.add("域名/路径含广告特征词：" + join(adHit, ","));
        } else if (!statsHit.isEmpty()) {
            c.category = "stats"; c.categoryLabel = "疑似统计";
            c.reasons.add("域名/路径含统计/推送特征词：" + join(statsHit, ","));
        } else if (brandInHost) {
            c.category = "main"; c.categoryLabel = "主业务";
            c.reasons.add("域名含目标包名品牌词「" + brand + "」且无广告/统计特征");
        } else if (host.startsWith("api.") || host.startsWith("www.")
                || host.startsWith("m.")) {
            c.category = "unknown"; c.categoryLabel = "不确定";
            c.reasons.add("api/www/m 前缀但与包名品牌词无对应，可能是主业务，"
                    + "人工确认前不要屏蔽");
        } else {
            c.category = "unknown"; c.categoryLabel = "不确定";
            c.reasons.add("无广告/统计特征词，也无主业务对应证据");
        }
        if (c.sharedCdn)
            c.reasons.add("疑似共用 CDN 域名：屏蔽可能连带其他功能/应用资源");
        if (brandInHost && ("ad".equals(c.category)
                || "stats".equals(c.category)))
            c.reasons.add("同时含包名品牌词「" + brand
                    + "」：可能是自有广告/统计子域，屏蔽前看影响面");
        c.blockCandidate = !"main".equals(c.category);
        if (!c.blockCandidate)
            c.reasons.add("主业务默认不进屏蔽候选（防误拦），如确需屏蔽请人工勾选");
    }

    private static boolean hasCdnToken(String host) {
        for (String lab : host.split("[.\\-]"))
            if (lab.equals("cdn") || lab.startsWith("cdn")
                    || lab.endsWith("cdn")) return true;
        return false;
    }

    /** 特征词命中：短词（ad/log/stat/track）要求词边界，防误伤。 */
    private static List<String> keyHits(String hay, String[] keys) {
        List<String> hits = new ArrayList<String>();
        String[] tokens = hay.split("[^a-z0-9]+");
        Set<String> tokenSet = new LinkedHashSet<String>();
        for (String t : tokens) if (!t.isEmpty()) tokenSet.add(t);
        for (String k : keys) {
            if (k.length() <= 5) {
                if (tokenSet.contains(k)) hits.add(k);
            } else if (hay.contains(k)) hits.add(k);
        }
        return hits;
    }

    private static String brandToken(String pkg) {
        if (pkg == null || pkg.trim().isEmpty()) return "";
        String[] parts = pkg.trim().toLowerCase(Locale.US).split("\\.");
        // com.example.app -> example；跳过通用段
        for (int i = 0; i < parts.length; i++) {
            String p = parts[i];
            if (p.length() >= 3 && !p.equals("com") && !p.equals("cn")
                    && !p.equals("net") && !p.equals("org")
                    && !p.equals("android") && !p.equals("app"))
                return p;
        }
        return "";
    }

    /** 路径模板化：数字/长 hex/UUID 段 -> {id}。 */
    public static String pathTemplate(String path) {
        if (path == null || path.isEmpty()) return "/";
        String p = path;
        int q = p.indexOf('?');
        if (q >= 0) p = p.substring(0, q);
        String[] segs = p.split("/", -1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < segs.length; i++) {
            if (i > 0) sb.append('/');
            String s = segs[i];
            if (s.matches("[0-9]+") || s.matches("[0-9a-fA-F]{16,}")
                    || s.matches("[0-9a-fA-F-]{32,}"))
                sb.append("{id}");
            else sb.append(s);
        }
        return sb.length() == 0 ? "/" : sb.toString();
    }

    // ---------------------------------------------------------------- 定位

    /**
     * 字符串原文定位。idx 可为 null（无工作区/无 dex）-> 低置信降级。
     * 调用方负责重型锁与封顶纪律（Bridge 走 withHeavyLock）。
     */
    public static LocateResult locate(DexIndex idx, String host,
            List<String> samplePaths, String targetPackage) {
        LocateResult r = new LocateResult();
        r.host = lower(trim(host));
        r.notes.add("定位口径：DexIndex 字符串池 + const-string xref 为基础，"
                + "桥接层再接 DexKit find_usage / jadx 方法上下文确认；"
                + "字符串命中不等于请求构造点命中");
        if (r.host.isEmpty()) {
            r.notes.add("域名为空，未定位");
            return r;
        }
        if (idx == null) {
            Evidence ev = new Evidence();
            ev.type = "none"; ev.matched = r.host;
            ev.location = "无目标 APK 工作区/dex，未搜";
            ev.attribution = "无归属证据";
            ev.confidence = "low";
            r.evidence.add(ev);
            r.notes.add("搜不到/未搜：降级域名规则屏蔽（DNS/SNI），不生成插件方案");
            return r;
        }
        Set<String> distinctMethods = new LinkedHashSet<String>();
        boolean exactWithRefs = false, poolOnly = false, fragmentHit = false;
        DexIndex.SearchHits hits = idx.searchString(r.host, 50);
        r.stringHitsTotal = hits.total;
        r.stringHitsShown = hits.hits.size();
        if (hits.total > hits.hits.size()) r.truncated = true;
        int xrefBudget = 20;
        for (String hit : hits.hits) {
            boolean codeRef = hit.startsWith("[code-referenced] ");
            String s = hit.replaceFirst("^\\[(code-referenced|pool)\\] ", "");
            if (!codeRef) {
                boolean bounded = hostBoundaryHit(s, r.host);
                if (bounded) poolOnly = true;
                Evidence ev = new Evidence();
                ev.type = bounded ? "pool-only" : "substring-only";
                ev.matched = s;
                ev.location = bounded
                        ? "dex 字符串池（无 const-string 代码引用；"
                            + "注解/静态值未扫描）"
                        : "dex 字符串池子串命中但域名不在标签边界"
                            + "（可能是更长域名的一部分），不算定位证据";
                ev.attribution = "未落方法，归属不确定";
                ev.confidence = bounded ? "medium" : "low";
                r.evidence.add(ev);
                continue;
            }
            if (xrefBudget-- <= 0) { r.truncated = true; continue; }
            DexIndex.XrefResult xr = idx.xrefString(s, 50);
            if (xr.truncated) r.truncated = true;
            boolean exact = isExactHostString(s, r.host);
            boolean bounded = exact || hostBoundaryHit(s, r.host);
            for (DexIndex.Ref ref : xr.codeRefs) {
                Evidence ev = new Evidence();
                ev.type = exact ? "exact-host"
                        : bounded ? "url-contains-host" : "substring-only";
                ev.matched = s;
                ev.cls = descriptorToDotted(ref.fromClass);
                String[] ms = splitMethod(ref.fromMethod);
                ev.method = ms[0]; ev.signature = ms[1];
                ev.location = "dex" + ref.dexIndex + " " + ref.fromMethod
                        + " @" + ref.pc + " " + ref.opcodeName;
                ev.attribution = attribution(ev.cls, targetPackage);
                ev.confidence = exact ? "high"
                        : bounded ? "medium" : "low";
                r.evidence.add(ev);
                distinctMethods.add(ref.fromMethod);
                if (exact) exactWithRefs = true;
            }
            if (xr.codeRefs.isEmpty()) {
                boolean bounded2 = hostBoundaryHit(s, r.host);
                if (bounded2) poolOnly = true;
                Evidence ev = new Evidence();
                ev.type = bounded2 ? "pool-only" : "substring-only";
                ev.matched = s;
                ev.location = bounded2
                        ? "字符串池命中但 xref 无代码引用（封顶/未扫描区）"
                        : "字符串池子串命中但域名不在标签边界，"
                            + "不算定位证据";
                ev.attribution = "未落方法，归属不确定";
                ev.confidence = bounded2 ? "medium" : "low";
                r.evidence.add(ev);
            }
        }
        // 路径碎片（拼接域名/路径段的降级证据，只算中）
        if (samplePaths != null) {
            int fragBudget = 3;
            Set<String> seenFrag = new LinkedHashSet<String>();
            for (String p : samplePaths) {
                if (fragBudget <= 0) break;
                String frag = distinctiveFragment(p);
                if (frag.isEmpty() || !seenFrag.add(frag)) continue;
                fragBudget--;
                DexIndex.SearchHits fh = idx.searchString(frag, 10);
                if (fh.total == 0) continue;
                for (String hit : fh.hits) {
                    String s = hit.replaceFirst(
                            "^\\[(code-referenced|pool)\\] ", "");
                    if (s.toLowerCase(Locale.US).contains(r.host)) continue;
                    Evidence ev = new Evidence();
                    ev.type = "path-fragment"; ev.matched = s;
                    ev.location = "路径碎片「" + frag + "」命中字符串池"
                            + (hit.startsWith("[code-referenced]")
                                    ? "且被 const-string 引用（未逐条展开 xref）"
                                    : "（仅池中）");
                    ev.attribution = "碎片证据，归属不确定";
                    ev.confidence = "medium";
                    fragmentHit = true;
                    r.evidence.add(ev);
                    break; // 每碎片只留一条代表证据防刷屏
                }
            }
        }
        // 广告 SDK 特征（只算中，与域名无直接关联证据时明示）
        for (SdkFeature f : SDK_FEATURES) {
            String desc = "L" + f.prefix.replace('.', '/');
            DexIndex.SearchHits sh = idx.searchClass(desc, 3);
            if (sh.total <= 0) continue;
            Evidence ev = new Evidence();
            ev.type = "sdk-feature";
            ev.matched = f.name + " " + f.prefix;
            ev.location = "包内含该 SDK 类（命中 " + sh.total + " 类，示例 "
                    + (sh.hits.isEmpty() ? "-" : sh.hits.get(0)) + "）；来源："
                    + f.source + "（特征库 v" + SDK_FEATURE_VERSION + "）";
            ev.cls = f.prefix;
            ev.attribution = "第三方 SDK 包名前缀；与域名 " + r.host
                    + " 无直接关联证据，仅说明包内含此 SDK";
            ev.confidence = "medium";
            r.evidence.add(ev);
        }
        r.distinctMethods = distinctMethods.size();
        /* 截断时未展开部分可能含更多引用方法：唯一性未确认，
         * 绝不标 unique（插件门据此要求人工选方法）。 */
        for (Evidence ev : r.evidence)
            ev.unique = !r.truncated && distinctMethods.size() == 1
                    && ("exact-host".equals(ev.type)
                            || "url-contains-host".equals(ev.type));
        if (exactWithRefs) {
            r.confidence = "high"; r.confidenceLabel = "高";
        } else if (poolOnly || fragmentHit || hasSdk(r)) {
            r.confidence = "medium"; r.confidenceLabel = "中";
            r.notes.add("中置信：原文未落具体方法/碎片/SDK 特征，须人工核对"
                    + "后再决定插件方案；SDK 特征不能单独支撑改包");
        } else {
            r.confidence = "low"; r.confidenceLabel = "低";
            Evidence ev = new Evidence();
            ev.type = "none"; ev.matched = r.host;
            ev.location = "dex 字符串池搜不到该域名（可能拼接/加密/服务器下发/"
                    + "Flutter-native/加固）";
            ev.attribution = "无归属证据";
            ev.confidence = "low";
            r.evidence.add(ev);
            r.notes.add("低置信：降级域名规则屏蔽（DNS/SNI），不自动执行"
                    + "插件/改包");
        }
        if (r.truncated)
            r.notes.add("结果已封顶截断（字符串命中 " + r.stringHitsTotal
                    + " 条只展开部分，xref 每目标封顶），大包降级明示："
                    + "未展开部分可能含更多引用方法");
        // 最佳插件证据：高置信优先、非构造器/静态块
        for (Evidence ev : r.evidence) {
            if (!"exact-host".equals(ev.type)
                    && !"url-contains-host".equals(ev.type)) continue;
            if (ev.method.isEmpty() || ev.method.startsWith("<")) continue;
            if (r.best == null
                    || ("high".equals(ev.confidence)
                            && !"high".equals(r.best.confidence)))
                r.best = ev;
        }
        return r;
    }

    private static boolean hasSdk(LocateResult r) {
        for (Evidence e : r.evidence)
            if ("sdk-feature".equals(e.type)) return true;
        return false;
    }

    static boolean isExactHostString(String s, String host) {
        String ls = s.trim().toLowerCase(Locale.US);
        int scheme = ls.indexOf("://");
        if (scheme >= 0) ls = ls.substring(scheme + 3);
        else if (ls.startsWith("//")) ls = ls.substring(2);
        int at = ls.lastIndexOf('@');
        int slash = ls.indexOf('/');
        if (at >= 0 && (slash < 0 || at < slash))
            ls = ls.substring(at + 1);
        int end = ls.length();
        for (char sep : new char[]{'/', '?', '#', ':'}) {
            int i = ls.indexOf(sep);
            if (i >= 0 && i < end) end = i;
        }
        String h = ls.substring(0, end);
        while (h.endsWith(".")) h = h.substring(0, h.length() - 1);
        return h.equals(host);
    }

    /** host 在字符串中是否落在标签边界：前邻 alnum/- 说明是更长
     *  标签的一部分（fakeads.example.com），后邻 .标签 说明 host
     *  只是别人子域（ads.example.com.evil.com），都不算命中该域名。
     *  前邻 '.'（子域）与后邻 /:?#端口/串尾算边界。 */
    static boolean hostBoundaryHit(String s, String host) {
        String ls = s.toLowerCase(Locale.US);
        int from = 0;
        while (true) {
            int i = ls.indexOf(host, from);
            if (i < 0) return false;
            boolean beforeOk = i == 0
                    || !isHostChar(ls.charAt(i - 1));
            int j = i + host.length();
            boolean afterOk;
            if (j >= ls.length()) afterOk = true;
            else {
                char c = ls.charAt(j);
                if (isHostChar(c)) afterOk = false;
                else if (c == '.')
                    afterOk = j + 1 >= ls.length()
                            || !isHostChar(ls.charAt(j + 1));
                else afterOk = true;
            }
            if (beforeOk && afterOk) return true;
            from = i + 1;
        }
    }

    private static boolean isHostChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                || c == '-';
    }

    private static String distinctiveFragment(String path) {
        if (path == null) return "";
        String p = pathTemplate(path);
        String[] segs = p.split("/");
        for (String s : segs) {
            String t = s.replace("{id}", "");
            if (t.length() >= 8 && t.matches("[A-Za-z0-9_\\-.]+"))
                return t;
        }
        return "";
    }

    private static String attribution(String dottedCls, String targetPackage) {
        if (dottedCls == null || dottedCls.isEmpty()) return "归属未知";
        if (targetPackage != null && !targetPackage.trim().isEmpty()) {
            String tp = targetPackage.trim();
            if (dottedCls.equals(tp) || dottedCls.startsWith(tp + "."))
                return "目标应用自身包（" + tp + "）内类";
            int dot = tp.lastIndexOf('.');
            if (dot > 0) {
                String vendor = tp.substring(0, dot);
                if (dottedCls.startsWith(vendor + "."))
                    return "目标应用同厂商包（" + vendor + ".*）内类，"
                            + "非目标包名正下方";
            }
        }
        String[] parts = dottedCls.split("\\.");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(3, parts.length); i++) {
            if (i > 0) sb.append('.');
            sb.append(parts[i]);
        }
        return "第三方/SDK 包（" + sb + "…），非目标包名下";
    }

    static String descriptorToDotted(String desc) {
        if (desc == null) return "";
        String d = desc.trim();
        if (d.startsWith("L") && d.endsWith(";"))
            d = d.substring(1, d.length() - 1);
        return d.replace('/', '.');
    }

    /** "Lcom/foo/Bar;->baz(I)V" -> ["baz","(I)V"] */
    static String[] splitMethod(String full) {
        if (full == null) return new String[]{"", ""};
        int arrow = full.indexOf("->");
        String rest = arrow >= 0 ? full.substring(arrow + 2) : full;
        int paren = rest.indexOf('(');
        if (paren < 0) return new String[]{rest, ""};
        return new String[]{rest.substring(0, paren), rest.substring(paren)};
    }

    // ---------------------------------------------------------------- 方案

    /** 域名规则文本（广告拦截助手 DNS/SNI 清单：一行一域名，# 为注释）。 */
    public static String domainRuleText(String host, String targetPackage,
            String targetVersion, String categoryLabel) {
        StringBuilder sb = new StringBuilder();
        sb.append("# 抓包定位屏蔽 域名规则（DNS/SNI）\n");
        sb.append("# 目标包名: ").append(nz(targetPackage)).append('\n');
        sb.append("# 目标版本: ").append(nz(targetVersion)).append('\n');
        sb.append("# 分类: ").append(nz(categoryLabel)).append('\n');
        sb.append("# 说明: 精确域名一行一条；导入广告拦截助手后由其 DNS/SNI "
                + "拦截生效，本文件本身不拦截\n");
        sb.append(lower(trim(host))).append('\n');
        return sb.toString();
    }

    /** 影响面预览文案。 */
    public static List<String> impactNotes(Candidate c,
            List<Candidate> all) {
        List<String> out = new ArrayList<String>();
        if (c == null) return out;
        out.add("同域名路径模板 " + c.pathTemplates.size() + " 个："
                + join(new ArrayList<String>(c.pathTemplates), "、")
                + "（域名规则会拦该域名全部路径，不只广告路径）");
        out.add("抓包内该域名请求 " + c.count + " 次（" + c.entryCount
                + " 条记录），方法 " + join(new ArrayList<String>(c.methods), ",")
                + "，状态码 " + c.statuses);
        if (c.sharedCdn)
            out.add("警告：疑似共用 CDN，屏蔽可能连带图片/资源/其他功能，"
                    + "建议先影子验证");
        String reg = registrable(c.host);
        List<String> siblings = new ArrayList<String>();
        if (all != null) for (Candidate o : all)
            if (!o.host.equals(c.host) && registrable(o.host).equals(reg))
                siblings.add(o.host + "(" + o.categoryLabel + ")");
        if (!siblings.isEmpty())
            out.add("同注册域其他子域（不在本次屏蔽内）：" + join(siblings, "、"));
        if ("main".equals(c.category))
            out.add("警告：分类为主业务，屏蔽大概率导致主功能不可用");
        return out;
    }

    private static String registrable(String host) {
        String[] p = host.split("\\.");
        if (p.length <= 2) return host;
        return p[p.length - 2] + "." + p[p.length - 1];
    }

    /** P1-5 中置信门：中置信须人工确认、非唯一须选方法，否则只给域名规则。 */
    public static class PluginGate {
        public boolean allowed = false;
        public boolean needsConfirm = false;
        public boolean needsSelection = false;
        public String warning = "";
    }
    public static PluginGate pluginGate(Evidence best, int distinctMethods,
            boolean userConfirmed, boolean userSelected) {
        PluginGate g = new PluginGate();
        if (best == null || best.cls.isEmpty() || best.method.isEmpty()) {
            g.warning = "定位未落具体方法，不生成插件方案，只给域名规则";
            return g;
        }
        if ("medium".equals(best.confidence) && !userConfirmed) {
            g.needsConfirm = true;
            g.warning = "⚠中置信定位（" + best.type + "）：字符串命中不等于"
                    + "请求构造点，生成插件前须人工看上下文并勾选确认；"
                    + "未确认只给域名规则";
            return g;
        }
        if ((distinctMethods > 1 || !best.unique) && !userSelected) {
            g.needsSelection = true;
            g.warning = "⚠非唯一命中（落 " + Math.max(distinctMethods, 2)
                    + " 个方法）：须在方法列表里选定一个再生成插件，"
                    + "不替你取第一个；未选只给域名规则";
            return g;
        }
        g.allowed = true;
        if ("medium".equals(best.confidence))
            g.warning = "中置信已人工确认生成（默认禁用，启用前再核对）";
        return g;
    }

    /** P1-6 服务端复核：host 合法性（不信前端 payload）。 */
    public static boolean isValidHost(String host) {
        if (host == null) return false;
        String h = host.trim().toLowerCase(java.util.Locale.US);
        if (h.length() < 4 || h.length() > 253) return false;
        if (h.contains("://") || h.contains("/") || h.contains(":")
                || h.contains("?") || h.contains("#") || h.contains("@")
                || h.contains("_") || h.contains(" ") || h.contains("*"))
            return false;
        String[] labels = h.split("\\.", -1);
        if (labels.length < 2) return false;
        for (String lab : labels) {
            if (lab.isEmpty() || lab.length() > 63
                    || lab.startsWith("-") || lab.endsWith("-"))
                return false;
            for (int i = 0; i < lab.length(); i++) {
                char c = lab.charAt(i);
                if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                        || c == '-')) return false;
            }
        }
        String tld = labels[labels.length - 1];
        if (tld.length() < 2) return false;
        for (int i = 0; i < tld.length(); i++)
            if (!Character.isLetter(tld.charAt(i))) return false;
        return true;
    }
    public static boolean isValidPackage(String pkg) {
        if (pkg == null) return false;
        String s = pkg.trim();
        return s.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+");
    }

    /** DexKit find_usage 文本摘要（桥接层填原文，这里纯逻辑提炼可测）。 */
    public static String dexkitUsageSummary(String dexkitText, String host) {
        if (dexkitText == null || dexkitText.trim().isEmpty())
            return "DexKit find_usage 未返回结果（降级：只靠字符串+xref）";
        if (dexkitText.startsWith("ERROR"))
            return "DexKit find_usage 不可用（降级明示）：" + dexkitText;
        int methods = 0, classes = 0;
        boolean sawMethods = false, sawClasses = false;
        boolean inMethods = false, inClasses = false;
        java.util.List<String> shown = new ArrayList<String>();
        for (String line : dexkitText.split("\n")) {
            String s = line.trim();
            if (s.contains("使用该字符串的方法")) { inMethods = true; inClasses = false; continue; }
            if (s.contains("使用该字符串的类")) { inClasses = true; inMethods = false; continue; }
            if (s.startsWith("共 ") && s.contains("个方法")) {
                try { methods = Integer.parseInt(s.substring(2, s.indexOf(" 个")));
                    sawMethods = true; }
                catch (Exception ignored) {}
                continue;
            }
            if (s.startsWith("共 ") && s.contains("个类")) {
                try { classes = Integer.parseInt(s.substring(2, s.indexOf(" 个")));
                    sawClasses = true; }
                catch (Exception ignored) {}
                continue;
            }
            if ((inMethods || inClasses) && s.contains("->")
                    && shown.size() < 5) shown.add(s);
        }
        StringBuilder sb = new StringBuilder();
        if (!sawMethods && !sawClasses)
            return "DexKit find_usage 返回未解析出计数（格式不符，"
                    + "不报 0 命中；降级只靠字符串+xref）";
        sb.append("DexKit find_usage 确认：字符串子串含「").append(host)
          .append("」的方法 ").append(sawMethods ? methods : "?")
          .append(" 个、类 ").append(sawClasses ? classes : "?")
          .append(" 个");
        if (!shown.isEmpty()) sb.append("，示例 ").append(join(shown, "；"));
        sb.append("（DexKit usingStrings 语义，native 同进程、真机未验；"
                + "与 xref 互证，不单独升置信）");
        return sb.toString();
    }

    /** jadx 上下文片段：取含 host 的行及前后行，封顶；找不到明示。 */
    public static String jadxContextSnippet(String jadxText, String host,
            int maxChars) {
        if (jadxText == null || jadxText.trim().isEmpty())
            return "jadx 上下文未返回（降级：只靠字符串+xref）";
        if (jadxText.startsWith("ERROR"))
            return "jadx 上下文不可用（降级明示）：" + jadxText;
        String[] lines = jadxText.split("\n");
        int hit = -1;
        for (int i = 0; i < lines.length; i++)
            if (lines[i].contains(host)) { hit = i; break; }
        StringBuilder sb = new StringBuilder();
        sb.append("jadx 方法上下文（只读反编译推断，非原始源码）：");
        if (hit < 0) {
            sb.append("反编译文本未直接出现域名原文（可能拼接/常量折叠），"
                    + "不能据此确认请求构造点");
            return sb.toString();
        }
        int from = Math.max(0, hit - 3), to = Math.min(lines.length, hit + 4);
        for (int i = from; i < to; i++) {
            if (sb.length() > maxChars) { sb.append("\n…(已截断)"); break; }
            sb.append("\n").append(lines[i].trim());
        }
        return sb.toString();
    }

    /**
     * 插件方案：method_hook，默认禁用。best 为空返回 null（明示不可生成）。
     * 返回值规格按签名返回类型给保守默认（void/null/false/0），人工预览确认。
     */
    public static PluginConfig.Plugin pluginPlan(String host,
            String targetPackage, Evidence best) {
        if (best == null || best.cls.isEmpty() || best.method.isEmpty())
            return null;
        PluginConfig.Plugin p = new PluginConfig.Plugin();
        p.id = "capture_" + sha256Hex(lower(trim(host)) + "|"
                + nz(targetPackage) + "|" + best.cls + "->" + best.method
                + nz(best.signature))
                .substring(0, 12);
        p.enabled = false; // 默认禁用，预览全文后手动启用
        p.target = nz(targetPackage);
        p.type = PluginConfig.TYPE_METHOD_HOOK;
        p.name = "抓包屏蔽 " + lower(trim(host));
        p.cls = best.cls;
        p.method = best.method;
        p.signature = best.signature;
        p.returnSpec = defaultReturnSpec(best.signature);
        p.logArgs = true;
        p.text = "抓包定位屏蔽生成：域名 " + lower(trim(host))
                + " 原文落此方法（" + best.confidence + "置信，const-string xref"
                + "+DexKit/jadx 确认见定位页，未验真机请求构造点）。"
                + "默认禁用，人工确认后再启用。";
        return p;
    }

    static String defaultReturnSpec(String signature) {
        if (signature == null) return "";
        int close = signature.indexOf(')');
        if (close < 0 || close + 1 >= signature.length()) return "";
        char rt = signature.charAt(close + 1);
        switch (rt) {
            case 'V': return "void";
            case 'Z': return "boolean:false";
            case 'B': return "byte:0";
            case 'S': return "short:0";
            case 'C': return "char:0";
            case 'I': return "int:0";
            case 'J': return "long:0";
            case 'F': return "float:0";
            case 'D': return "double:0";
            default: return "null";
        }
    }

    public static String pluginPreview(PluginConfig.Plugin p) {
        if (p == null) return "无可生成插件方案（定位未落具体方法）";
        List<PluginConfig.Plugin> one = new ArrayList<PluginConfig.Plugin>();
        one.add(p);
        return "插件配置全文（PluginConfig 格式，默认禁用 enabled=0）：\n"
                + PluginConfig.serialize(one)
                + "字段：id=" + p.id + " target=" + p.target + " type=" + p.type
                + " cls=" + p.cls + " method=" + p.method
                + " signature=" + p.signature + " returnSpec=" + p.returnSpec
                + "\n启用方式：执行写入后到插件中心手动打开开关，重启目标生效；"
                + "撤销即删除该插件。";
    }

    /** 改包方案说明（抓包流程不自动执行；主干已有 dexlib2 后端）。 */
    public static String repackNote() {
        return "改包方案（优先级最低，抓包流程不自动执行）：主干已有 "
                + "dexlib2 后端（smali_patch backend=dexlib2，可新增引用/类/"
                + "方法/payload），改方法返回空/跳过请求须高置信定位且特征"
                + "命中不能单独支撑，人工在对话里确认后再改；改包须卸载原版"
                + "装改包版、签名变化影响登录/更新。";
    }

    // ---------------------------------------------------------------- 影子/记录

    /** 影子回放计数：基于导入抓包计数，非真机实时。 */
    public static Map<String, Object> shadowCount(List<Entry> entries,
            String host) {
        String h = lower(trim(host));
        int exact = 0, exactEntries = 0, sub = 0;
        Set<String> paths = new LinkedHashSet<String>();
        if (entries != null) for (Entry e : entries) {
            if (e.host.equals(h)) {
                exact += e.count; exactEntries++;
                paths.add(pathTemplate(e.path));
            } else if (e.host.endsWith("." + h)) {
                sub += e.count;
            }
        }
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("host", h);
        m.put("shadowHits", exact);
        m.put("shadowEntries", exactEntries);
        m.put("subdomainHitsNotBlocked", sub);
        m.put("pathTemplates", new ArrayList<String>(paths));
        m.put("note", "影子验证基于导入抓包回放计数，只记录将拦什么、不真拦；"
                + "非真机实时命中");
        return m;
    }

    public static class Record {
        public String id = "", targetPackage = "", targetVersion = "";
        public String host = "", category = "", confidence = "";
        public String location = "";       // 类->方法 或域名规则
        /** domain / plugin */
        public String plan = "";
        /** shadow / active / revoked */
        public String status = "shadow";
        public int shadowHits = 0;
        public String createdAt = "", pluginId = "", ruleFile = "";
        public boolean sensitive = false;
        public String mode = MODE_PERSONAL;
    }

    public static String recordsToJson(List<Record> records) {
        List<Object> arr = new ArrayList<Object>();
        for (Record r : records) arr.add(recordToMap(r));
        return Json.write(arr);
    }

    public static List<Record> recordsFromJson(String text) {
        List<Record> out = new ArrayList<Record>();
        if (text == null || text.trim().isEmpty()) return out;
        Object o;
        try { o = Json.parse(text); }
        catch (RuntimeException e) {
            // P1-4：损坏明示抛错，绝不静默当空表被下一次执行整表覆盖
            throw new IllegalArgumentException("屏蔽记录文件损坏（JSON 解析"
                    + "失败：" + e.getMessage() + "），已拒绝当空表处理，"
                    + "请先备份/修复 records.json 再操作");
        }
        if (!(o instanceof List))
            throw new IllegalArgumentException("屏蔽记录文件损坏（根不是"
                    + "数组），已拒绝当空表处理，请先备份/修复 records.json");
        for (Object item : (List<?>) o) {
            if (!(item instanceof Map)) continue;
            @SuppressWarnings("unchecked")
            Map<String, Object> m = (Map<String, Object>) item;
            Record r = new Record();
            r.id = str(m.get("id")); r.targetPackage = str(m.get("targetPackage"));
            r.targetVersion = str(m.get("targetVersion"));
            r.host = str(m.get("host")); r.category = str(m.get("category"));
            r.confidence = str(m.get("confidence"));
            r.location = str(m.get("location")); r.plan = str(m.get("plan"));
            r.status = str(m.get("status")); r.shadowHits = intOf(m.get("shadowHits"), 0);
            r.createdAt = str(m.get("createdAt"));
            r.pluginId = str(m.get("pluginId")); r.ruleFile = str(m.get("ruleFile"));
            r.sensitive = bool(m.get("sensitive")); r.mode = str(m.get("mode"));
            out.add(r);
        }
        return out;
    }

    public static Map<String, Object> recordToMap(Record r) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("id", r.id); m.put("targetPackage", r.targetPackage);
        m.put("targetVersion", r.targetVersion); m.put("host", r.host);
        m.put("category", r.category); m.put("confidence", r.confidence);
        m.put("location", r.location); m.put("plan", r.plan);
        m.put("status", r.status); m.put("shadowHits", r.shadowHits);
        m.put("createdAt", r.createdAt); m.put("pluginId", r.pluginId);
        m.put("ruleFile", r.ruleFile); m.put("sensitive", r.sensitive);
        m.put("mode", r.mode);
        return m;
    }

    /** 版本变化明示需重新定位（不静默沿用）。 */
    public static String staleNote(Record r, String installedVersion) {
        if (r == null || installedVersion == null
                || installedVersion.trim().isEmpty()
                || r.targetVersion == null || r.targetVersion.trim().isEmpty())
            return "";
        if (installedVersion.trim().equals(r.targetVersion.trim())) return "";
        return "目标已更新（记录版本 " + r.targetVersion + "，当前 "
                + installedVersion.trim() + "）：定位可能失效，需重新抓包定位，"
                + "不要静默沿用旧屏蔽";
    }

    /** P1-4 撤销按实际产物逐项清（不看 plan 字段猜）。 */
    public static List<String> revokeArtifacts(Record r) {
        List<String> out = new ArrayList<String>();
        if (r == null) return out;
        if (r.ruleFile != null && !r.ruleFile.trim().isEmpty())
            out.add("domain:" + r.ruleFile.trim());
        if (r.pluginId != null && !r.pluginId.trim().isEmpty())
            out.add("plugin:" + r.pluginId.trim());
        return out;
    }
    /** 声称已写入却无产物标识时不许假撤销；影子无产物可撤销。 */
    public static String revokeBlockReason(Record r) {
        if (r == null) return "记录不存在";
        if ("revoked".equals(r.status)) return "";
        if ("written".equals(r.status) && revokeArtifacts(r).isEmpty())
            return "记录声称已写入（plan=" + r.plan + "）但无规则文件/"
                    + "插件标识，无法确认撤销对象，已拒绝标已撤销，"
                    + "请人工核对规则文件与插件中心";
        return "";
    }

    // ---------------------------------------------------------------- JSON 输出组装

    public static Map<String, Object> importToMap(ImportResult r) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("ok", true);
        m.put("format", r.format); m.put("schemaVersion", r.schemaVersion);
        m.put("source", r.source); m.put("capturedAt", r.capturedAt);
        m.put("targetPackage", r.targetPackage);
        m.put("targetVersion", r.targetVersion);
        m.put("sensitive", r.sensitive); m.put("mode", r.mode);
        m.put("personalBuild", r.personalBuild);
        m.put("modeLocked", true);
        m.put("bodyCharsKept", r.bodyCharsKept);
        m.put("bodiesTruncated", r.bodiesTruncated);
        m.put("entriesSha256", r.entriesSha256);
        m.put("hashVerified", r.hashVerified);
        m.put("entryCount", r.entries.size());
        m.put("warnings", r.warnings);
        m.put("aiNote", "对话只带抓包摘要+文件引用，完整抓包在文件里；"
                + "AI 用 capture_stats/capture_search/capture_get 查询，"
                + (MODE_PUBLIC.equals(r.mode)
                        ? "公开版工具返回脱敏字段"
                        : "个人版工具返回完整字段不脱敏")
                + "；AI 结论需人工对照，不自动改分类");
        List<Object> cands = new ArrayList<Object>();
        for (Candidate c : r.candidates) cands.add(candidateToMap(c, r.candidates));
        m.put("candidates", cands);
        // v5.3.2：不再把 entriesLite（整包样本/正文）回前端进对话；
        // 完整条目只在抓包文件里，AI 经 capture_* 工具按需查询。
        return m;
    }

    /** P1-3 落盘摘要：无条目样本/正文/头值，sample 剥离模板化。 */
    public static Map<String, Object> importPersistMap(ImportResult r) {
        Map<String, Object> m = importToMap(r);
        List<Object> cands = new ArrayList<Object>();
        for (Candidate c : r.candidates)
            cands.add(candidateToMap(c, r.candidates, true));
        m.put("candidates", cands);
        m.put("persistNote", "导入记录只存摘要：sampleUrl/samplePath "
                + "已剥离为 host+路径模板（去 query），敏感标记与锁定口径"
                + "随记录保存；抓包文件本体在 captures/（个人版原文/"
                + "公开版脱敏版）");
        return m;
    }

    public static Map<String, Object> candidateToMap(Candidate c,
            List<Candidate> all) {
        return candidateToMap(c, all, false);
    }
    public static Map<String, Object> candidateToMap(Candidate c,
            List<Candidate> all, boolean forPersist) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("host", c.host); m.put("count", c.count);
        m.put("entryCount", c.entryCount);
        m.put("methods", new ArrayList<String>(c.methods));
        List<Object> st = new ArrayList<Object>();
        for (Integer s : c.statuses) st.add(s);
        m.put("statuses", st);
        m.put("pathTemplates", new ArrayList<String>(c.pathTemplates));
        m.put("headerNames", new ArrayList<String>(c.headerNames));
        if (forPersist) {
            m.put("sampleUrl", "https://" + c.host
                    + pathTemplate(c.samplePath));
            m.put("samplePath", pathTemplate(c.samplePath));
        } else {
            m.put("sampleUrl", c.sampleUrl);
            m.put("samplePath", c.samplePath);
        }
        m.put("category", c.category); m.put("categoryLabel", c.categoryLabel);
        m.put("reasons", c.reasons); m.put("blockCandidate", c.blockCandidate);
        m.put("sharedCdn", c.sharedCdn);
        m.put("impact", impactNotes(c, all));
        return m;
    }

    public static Map<String, Object> locateToMap(LocateResult r) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("host", r.host); m.put("confidence", r.confidence);
        m.put("confidenceLabel", r.confidenceLabel);
        m.put("stringHitsTotal", r.stringHitsTotal);
        m.put("distinctMethods", r.distinctMethods);
        m.put("truncated", r.truncated); m.put("notes", r.notes);
        m.put("dexkitSummary", r.dexkitSummary);
        m.put("jadxSummary", r.jadxSummary);
        List<Object> opts = new ArrayList<Object>();
        java.util.Set<String> seenOpt = new java.util.LinkedHashSet<String>();
        for (Evidence e : r.evidence) {
            if (!"exact-host".equals(e.type)
                    && !"url-contains-host".equals(e.type)) continue;
            if (e.cls.isEmpty() || e.method.isEmpty()
                    || e.method.startsWith("<")) continue;
            String key = e.cls + "->" + e.method + e.signature;
            if (!seenOpt.add(key)) continue;
            Map<String, Object> om = new LinkedHashMap<String, Object>();
            om.put("cls", e.cls); om.put("method", e.method);
            om.put("signature", e.signature);
            om.put("confidence", e.confidence); om.put("type", e.type);
            om.put("unique", e.unique);
            opts.add(om);
        }
        m.put("methodOptions", opts);
        m.put("repackNote", repackNote());
        List<Object> evs = new ArrayList<Object>();
        for (Evidence e : r.evidence) evs.add(evidenceToMap(e));
        m.put("evidence", evs);
        m.put("best", r.best == null ? null : evidenceToMap(r.best));
        return m;
    }

    public static Map<String, Object> evidenceToMap(Evidence e) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("type", e.type); m.put("matched", e.matched);
        m.put("location", e.location); m.put("cls", e.cls);
        m.put("method", e.method); m.put("signature", e.signature);
        m.put("unique", e.unique); m.put("attribution", e.attribution);
        m.put("confidence", e.confidence);
        return m;
    }

    // ------------------------------------------ 抓包文件/摘要/工具查询 v5.3.2
    // 文件形态：抓包 JSON 存 captures/capture-<时间>.json（桥接层落盘），
    // 对话只带摘要+文件引用；AI 用 capture_stats/search/get 只读查询
    // 当前文件。去噪只影响展示/返回，不改落盘原文件。返回封顶一律
    // 明示截断，失败明示，不假成功；口径绑构建变体（个人完整/公开脱敏）。

    public static final int SUMMARY_MAX_CHARS = 2000;
    public static final int SUMMARY_CANDIDATE_CAP = 20;
    public static final int STATS_DOMAIN_CAP = 20;
    public static final int SEARCH_PAGE_SIZE_MAX = 20;
    public static final int GET_IDS_MAX = 5;
    public static final int GET_BODY_MAX_CHARS = 4000;
    public static final int GET_TOTAL_MAX_CHARS = 24000;
    /** 超长参数折叠阈值/保留前缀（去噪口径）。 */
    public static final int DENOISE_LONG_VALUE = 200;
    public static final int DENOISE_KEEP_PREFIX = 80;

    /** 当前抓包文件引用（摘要与工具必须指向同一份，界面明示）。 */
    public static class CaptureFileRef {
        public String name = "", relPath = "", sha256 = "";
        public String importedAt = "", source = "", mode = "";
        public int entryCount = 0;
        public String targetPackage = "";
    }

    public static Map<String, Object> fileRefToMap(CaptureFileRef f) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        if (f == null) return m;
        m.put("name", f.name); m.put("path", f.relPath);
        m.put("sha256", f.sha256);
        m.put("sha256Prefix", f.sha256.length() > 16
                ? f.sha256.substring(0, 16) : f.sha256);
        m.put("importedAt", f.importedAt); m.put("source", f.source);
        m.put("entryCount", f.entryCount);
        m.put("targetPackage", f.targetPackage); m.put("mode", f.mode);
        return m;
    }

    private static String capText(String s, int max) {
        String t = nz(s);
        return t.length() <= max ? t
                : t.substring(0, Math.max(0, max - 1)) + "…";
    }

    private static String modeLine(String mode) {
        return MODE_PUBLIC.equals(mode)
                ? "公开版脱敏（构建锁定）：文件与工具均为脱敏字段"
                    + "（无头值/正文/query，路径模板化）"
                : "个人版完整不脱敏（构建锁定）：文件为原文，"
                    + "工具返回完整字段";
    }

    /**
     * 对话摘要（≤约2000字）：总条数/包名/文件引用（路径+sha256 前缀）/
     * 候选域名表（按条数降序，封顶明示共 N 展示前 M）/明示用工具查
     * 不要猜。生成失败抛错由桥接层明示，绝不回退整包拼文字。
     */
    public static String buildAiSummary(ImportResult r, CaptureFileRef f) {
        if (r == null || r.entries.isEmpty() || f == null
                || f.relPath.isEmpty())
            throw new IllegalArgumentException(
                    "抓包摘要生成失败（无条目或无文件引用），未把抓包拼进对话");
        List<Candidate> cands = new ArrayList<Candidate>(r.candidates);
        Collections.sort(cands, new Comparator<Candidate>() {
            public int compare(Candidate a, Candidate b) {
                if (b.count != a.count) return b.count - a.count;
                return a.host.compareTo(b.host);
            }
        });
        long reqTotal = 0;
        for (Entry e : r.entries) reqTotal += e.count;
        String head = "【抓包摘要】完整抓包已存文件，不在对话里。\n"
                + "文件: " + f.relPath + " sha256:"
                + (f.sha256.length() > 16 ? f.sha256.substring(0, 16)
                        : f.sha256) + "…\n"
                + "目标包名: " + capText(r.targetPackage.isEmpty()
                        ? "(未定)" : r.targetPackage, 100)
                + (r.targetVersion.isEmpty() ? ""
                        : " 版本: " + capText(r.targetVersion, 40))
                + " 总条数: " + r.entries.size()
                + "（请求次数合计 " + reqTotal + "）\n"
                + "来源: " + capText(f.source, 80)
                + " 格式: " + ("har".equals(r.format) ? "HAR"
                        : "schema v" + r.schemaVersion)
                + " 导入时间: " + capText(f.importedAt, 40)
                + " 抓取时间: " + capText(r.capturedAt.isEmpty()
                        ? "-" : r.capturedAt, 40) + "\n"
                + "口径: " + modeLine(r.mode) + "\n";
        String foot = "\n需要看具体请求用 capture_stats / capture_search / "
                + "capture_get 查询当前文件（先 search 命中拿 id，再 get "
                + "取单条），不要凭摘要猜样本内容。";
        int cap = Math.min(SUMMARY_CANDIDATE_CAP, cands.size());
        while (true) {
            StringBuilder sb = new StringBuilder(head);
            sb.append("候选域名（共 ").append(cands.size())
                    .append(" 个，展示前 ").append(cap)
                    .append(" 个，按条数降序）:");
            for (int i = 0; i < cap; i++) {
                Candidate c = cands.get(i);
                sb.append("\n- ").append(capText(c.host, 80))
                        .append(" | ").append(c.categoryLabel)
                        .append(" | ").append(c.count).append("次/")
                        .append(c.entryCount).append("条");
            }
            if (cap < cands.size())
                sb.append("\n…其余 ").append(cands.size() - cap)
                        .append(" 个域名未展示（封顶），用 capture_stats 看分布");
            sb.append(foot);
            if (sb.length() <= SUMMARY_MAX_CHARS || cap == 0)
                return sb.toString();
            cap--;
        }
    }

    /** 公开版落盘文件：脱敏 schema v1（完整原文不落盘，口径不回退）。 */
    public static String desensitizedSchemaJson(ImportResult r) {
        Map<String, Object> root = new LinkedHashMap<String, Object>();
        root.put("schemaVersion", SCHEMA_VERSION);
        root.put("source", r.source);
        root.put("capturedAt", r.capturedAt);
        root.put("targetPackage", r.targetPackage);
        root.put("targetVersion", r.targetVersion);
        root.put("sensitive", r.sensitive);
        root.put("desensitized", true);
        List<Object> arr = new ArrayList<Object>();
        for (Entry e : r.entries) {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("url", e.url); m.put("host", e.host);
            m.put("path", e.path); m.put("method", e.method);
            m.put("status", e.status); m.put("count", e.count);
            if (!e.time.isEmpty()) m.put("startedDateTime", e.time);
            m.put("headerNames", e.headerNames);
            arr.add(m);
        }
        root.put("entries", arr);
        return Json.write(root);
    }

    // ---- 本地去噪（展示/返回层，不改原文件）----

    /** URL 解码：%XX 按 UTF-8，query/form 里 + 为空格；坏 % 原样保留。 */
    public static String urlDecode(String s, boolean plusAsSpace) {
        String t = nz(s);
        java.io.ByteArrayOutputStream bos =
                new java.io.ByteArrayOutputStream();
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c == '%' && i + 2 < t.length()) {
                int hi = Character.digit(t.charAt(i + 1), 16);
                int lo = Character.digit(t.charAt(i + 2), 16);
                if (hi >= 0 && lo >= 0) {
                    bos.write((hi << 4) + lo);
                    i += 2;
                    continue;
                }
            }
            if (bos.size() > 0) {
                out.append(new String(bos.toByteArray(),
                        StandardCharsets.UTF_8));
                bos.reset();
            }
            out.append(c == '+' && plusAsSpace ? ' ' : c);
        }
        if (bos.size() > 0)
            out.append(new String(bos.toByteArray(),
                    StandardCharsets.UTF_8));
        return out.toString();
    }

    private static final String[] TRACKER_KEY_PREFIXES = {
        "_ltracker", "ut_", "utm_", "_utm", "umeng", "sensors", "$",
        "track_", "tracking", "beacon", "analytics_", "stat_"
    };

    /** 埋点键识别（_ltracker_、ut_、utm_、umeng、sensors 等整组折叠）。 */
    public static boolean isTrackerKey(String key) {
        String k = lower(key);
        if (k.isEmpty()) return false;
        if (k.contains("tracker") || k.equals("track")
                || k.equals("beacon")) return true;
        for (String p : TRACKER_KEY_PREFIXES)
            if (k.startsWith(p)) return true;
        return false;
    }

    /** 超长值折叠：前 80 字…(共 N 字)，阈值 >200 字。 */
    public static String foldLongValue(String v) {
        String t = nz(v);
        if (t.length() <= DENOISE_LONG_VALUE) return t;
        return t.substring(0, DENOISE_KEEP_PREFIX)
                + "…(共" + t.length() + "字)";
    }

    /** query/form 去噪：解码、埋点整组折叠计数、超长参数折叠。 */
    public static String denoiseParams(String query) {
        List<String> kept = new ArrayList<String>();
        List<String> trackerKeys = new ArrayList<String>();
        for (String pair : nz(query).split("&", -1)) {
            if (pair.isEmpty()) continue;
            int eq = pair.indexOf('=');
            String k = urlDecode(eq >= 0 ? pair.substring(0, eq) : pair,
                    true);
            String v = eq >= 0 ? urlDecode(pair.substring(eq + 1), true)
                    : "";
            boolean tracker = isTrackerKey(k)
                    || (v.length() > 60 && (v.contains("_ltracker_")
                            || v.contains("\"ut_")
                            || v.contains("utm_")));
            if (tracker) {
                trackerKeys.add(capText(k, 40));
            } else {
                kept.add(k + (eq >= 0 ? "=" + foldLongValue(v) : ""));
            }
        }
        if (!trackerKeys.isEmpty()) {
            StringBuilder tb = new StringBuilder("[埋点参数×")
                    .append(trackerKeys.size()).append("已折叠: ");
            int show = Math.min(6, trackerKeys.size());
            for (int i = 0; i < show; i++) {
                if (i > 0) tb.append(",");
                tb.append(trackerKeys.get(i));
            }
            if (trackerKeys.size() > show)
                tb.append("等").append(trackerKeys.size()).append("个");
            kept.add(tb.append("]").toString());
        }
        return join(kept, "&");
    }

    /** URL 去噪展示：路径解码、query 解码+埋点/超长折叠、fragment 折叠。 */
    public static String denoiseUrl(String url) {
        String u = nz(url);
        String frag = "";
        int hash = u.indexOf('#');
        if (hash >= 0) {
            frag = "#" + foldLongValue(urlDecode(u.substring(hash + 1),
                    false));
            u = u.substring(0, hash);
        }
        int q = u.indexOf('?');
        if (q < 0) return foldLongUrlBase(urlDecode(u, false)) + frag;
        String base = foldLongUrlBase(urlDecode(u.substring(0, q), false));
        String params = denoiseParams(u.substring(q + 1));
        return base + (params.isEmpty() ? "" : "?" + params) + frag;
    }

    private static String foldLongUrlBase(String base) {
        return base.length() <= 500 ? base
                : base.substring(0, 400) + "…(URL路径共"
                        + base.length() + "字已折叠)";
    }

    /** 正文去噪：form 编码走参数去噪，其余原文（封顶由 get 明示）。 */
    public static String denoiseBody(String body) {
        String b = nz(body);
        if (b.length() > 0 && b.indexOf('=') > 0
                && b.indexOf('&') > 0 && b.indexOf(' ') < 0
                && !b.startsWith("{") && !b.startsWith("<")
                && !b.startsWith("["))
            return denoiseParams(b);
        return b;
    }

    private static final java.util.Set<String> VOLATILE_KEYS =
            new java.util.HashSet<String>(java.util.Arrays.asList(
                    "ts", "timestamp", "time", "_", "nonce", "random",
                    "rand", "request_id", "requestid", "trace_id",
                    "traceid", "sign", "signature"));

    /**
     * 重复归一键：同方法+同域名+同路径，query 归一（排序、去埋点/
     * 易变参数、解码）后相同即重复。只用于展示合并计数。
     */
    public static String normalizedDupKey(Entry e) {
        String path = nz(e.path);
        String query = "";
        int q = path.indexOf('?');
        if (q >= 0) {
            query = path.substring(q + 1);
            path = path.substring(0, q);
        } else if (!nz(e.url).isEmpty()) {
            int uq = e.url.indexOf('?');
            if (uq >= 0) query = e.url.substring(uq + 1);
        }
        List<String> parts = new ArrayList<String>();
        for (String pair : query.split("&", -1)) {
            if (pair.isEmpty()) continue;
            int eq = pair.indexOf('=');
            String k = urlDecode(eq >= 0 ? pair.substring(0, eq) : pair,
                    true);
            String lk = lower(k);
            if (isTrackerKey(k) || VOLATILE_KEYS.contains(lk)) continue;
            String v = eq >= 0 ? urlDecode(pair.substring(eq + 1), true)
                    : "";
            parts.add(k + "=" + (v.length() > DENOISE_LONG_VALUE
                    ? sha256Hex(v) : v));
        }
        Collections.sort(parts);
        return e.method + "|" + e.host + "|"
                + urlDecode(path, false) + "|" + join(parts, "&");
    }

    /** 每条的重复合并数（全文件口径，含自身，1=不重复）。 */
    public static Map<Integer, Integer> dupCounts(List<Entry> entries) {
        Map<String, Integer> byKey = new LinkedHashMap<String, Integer>();
        for (Entry e : entries) {
            String k = normalizedDupKey(e);
            Integer n = byKey.get(k);
            byKey.put(k, n == null ? 1 : n + 1);
        }
        Map<Integer, Integer> out = new LinkedHashMap<Integer, Integer>();
        for (Entry e : entries)
            out.put(e.id, byKey.get(normalizedDupKey(e)));
        return out;
    }

    private static String fileHead(CaptureFileRef f, ImportResult r) {
        return "当前抓包文件: " + (f == null ? "(未知)" : f.relPath)
                + " sha256:" + (f == null ? ""
                        : (f.sha256.length() > 16
                                ? f.sha256.substring(0, 16) : f.sha256)
                                + "…")
                + " 目标包名: " + (r.targetPackage.isEmpty()
                        ? "(未定)" : r.targetPackage)
                + " 口径: " + (MODE_PUBLIC.equals(r.mode)
                        ? "公开版脱敏" : "个人版完整") + "\n";
    }

    /** capture_stats：总条数/域名/方法/状态码分布/时间范围，封顶明示。 */
    public static String captureStatsText(ImportResult r,
            CaptureFileRef f) {
        StringBuilder sb = new StringBuilder(fileHead(f, r));
        long reqTotal = 0;
        Map<String, int[]> byHost = new LinkedHashMap<String, int[]>();
        Map<String, Integer> byMethod = new TreeMap<String, Integer>();
        Map<Integer, Integer> byStatus = new TreeMap<Integer, Integer>();
        String tMin = "", tMax = "";
        for (Entry e : r.entries) {
            reqTotal += e.count;
            int[] hc = byHost.get(e.host);
            if (hc == null) { hc = new int[2]; byHost.put(e.host, hc); }
            hc[0] += e.count; hc[1]++;
            Integer mc = byMethod.get(e.method);
            byMethod.put(e.method, mc == null ? 1 : mc + 1);
            Integer sc = byStatus.get(e.status);
            byStatus.put(e.status, sc == null ? 1 : sc + 1);
            if (!e.time.isEmpty()) {
                if (tMin.isEmpty() || e.time.compareTo(tMin) < 0)
                    tMin = e.time;
                if (tMax.isEmpty() || e.time.compareTo(tMax) > 0)
                    tMax = e.time;
            }
        }
        Map<String, String> catByHost =
                new LinkedHashMap<String, String>();
        for (Candidate c : r.candidates)
            catByHost.put(c.host, c.categoryLabel);
        sb.append("总条数: ").append(r.entries.size())
                .append("（请求次数合计 ").append(reqTotal).append("）\n");
        sb.append("时间范围: ");
        if (!tMin.isEmpty())
            sb.append(tMin).append(" ~ ").append(tMax)
                    .append("（条目时间原文）\n");
        else
            sb.append("条目无时间字段，抓取时间 ")
                    .append(r.capturedAt.isEmpty() ? "-" : r.capturedAt)
                    .append("\n");
        List<Map.Entry<String, int[]>> hosts =
                new ArrayList<Map.Entry<String, int[]>>(byHost.entrySet());
        Collections.sort(hosts,
                new Comparator<Map.Entry<String, int[]>>() {
                    public int compare(Map.Entry<String, int[]> a,
                            Map.Entry<String, int[]> b) {
                        if (b.getValue()[0] != a.getValue()[0])
                            return b.getValue()[0] - a.getValue()[0];
                        return a.getKey().compareTo(b.getKey());
                    }
                });
        int show = Math.min(STATS_DOMAIN_CAP, hosts.size());
        sb.append("域名分布（共 ").append(hosts.size())
                .append(" 个，展示前 ").append(show).append(" 个）:");
        for (int i = 0; i < show; i++) {
            Map.Entry<String, int[]> h = hosts.get(i);
            sb.append("\n- ").append(capText(h.getKey(), 80))
                    .append(" | ").append(catByHost.containsKey(h.getKey())
                            ? catByHost.get(h.getKey()) : "不确定")
                    .append(" | ").append(h.getValue()[0]).append("次/")
                    .append(h.getValue()[1]).append("条");
        }
        if (hosts.size() > show)
            sb.append("\n…其余 ").append(hosts.size() - show)
                    .append(" 个域名未展示（封顶 ").append(STATS_DOMAIN_CAP)
                    .append("），用 capture_search 按 domain 查");
        sb.append("\n方法分布: ");
        List<String> ms = new ArrayList<String>();
        for (Map.Entry<String, Integer> e : byMethod.entrySet())
            ms.add(e.getKey() + "×" + e.getValue());
        sb.append(capText(join(ms, " "), 400));
        sb.append("\n状态码分布: ");
        List<String> ss = new ArrayList<String>();
        for (Map.Entry<Integer, Integer> e : byStatus.entrySet())
            ss.add((e.getKey() == 0 ? "(无)" : String.valueOf(e.getKey()))
                    + "×" + e.getValue());
        sb.append(capText(join(ss, " "), 400));
        sb.append("\n查具体请求用 capture_search（domain/keyword/method/"
                + "status 可组合）拿 id，再 capture_get 取单条。");
        return sb.toString();
    }

    /**
     * capture_search：domain/keyword/method/status 可选组合+分页
     * （page_size 上限 20），返回命中总数+本页 id/方法/域名路径（去噪）/
     * 状态/时间，重复合并 ×N，不回完整头/正文，无命中明示。
     */
    public static String captureSearchText(ImportResult r,
            CaptureFileRef f, String domain, String keyword,
            String method, Integer status, int page, int pageSize) {
        List<String> notes = new ArrayList<String>();
        if (page < 1) { notes.add("page=" + page + " 不合法，已按第 1 页"); page = 1; }
        if (pageSize < 1) {
            notes.add("page_size=" + pageSize + " 不合法，已按 20");
            pageSize = SEARCH_PAGE_SIZE_MAX;
        }
        if (pageSize > SEARCH_PAGE_SIZE_MAX) {
            notes.add("page_size=" + pageSize + " 超上限 "
                    + SEARCH_PAGE_SIZE_MAX + "，已按 "
                    + SEARCH_PAGE_SIZE_MAX + " 封顶");
            pageSize = SEARCH_PAGE_SIZE_MAX;
        }
        String dom = lower(domain), kw = lower(keyword);
        String meth = upper(method, "");
        List<Entry> matched = new ArrayList<Entry>();
        for (Entry e : r.entries) {
            if (!dom.isEmpty() && !e.host.contains(dom)) continue;
            if (!meth.isEmpty() && !meth.equals(e.method)) continue;
            if (status != null && status.intValue() != e.status) continue;
            if (!kw.isEmpty()) {
                StringBuilder hay = new StringBuilder();
                hay.append(e.url).append(' ').append(denoiseUrl(e.url))
                        .append(' ').append(e.host).append(' ')
                        .append(e.path).append(' ').append(e.method)
                        .append(' ').append(e.status);
                for (String h : e.headerNames) hay.append(' ').append(h);
                for (String v : e.headerValues.values())
                    hay.append(' ').append(v);
                for (String v : e.responseHeaderValues.values())
                    hay.append(' ').append(v);
                hay.append(' ').append(e.requestBody)
                        .append(' ').append(e.responseBody);
                if (!hay.toString().toLowerCase(Locale.US).contains(kw))
                    continue;
            }
            matched.add(e);
        }
        StringBuilder sb = new StringBuilder(fileHead(f, r));
        String filter = "过滤: domain=" + (dom.isEmpty() ? "(不限)" : dom)
                + " keyword=" + (kw.isEmpty() ? "(不限)" : capText(keyword, 60))
                + " method=" + (meth.isEmpty() ? "(不限)" : meth)
                + " status=" + (status == null ? "(不限)" : status);
        if (matched.isEmpty()) {
            sb.append(filter).append("\n无命中（共 0 条），不要编造；"
                    + "换关键词/放宽过滤再查，或 capture_stats 看分布。");
            if (!notes.isEmpty()) sb.append("\n注: ").append(join(notes, "；"));
            return sb.toString();
        }
        // 重复合并：同归一键一组，代表取首条，×N 为组内命中条数
        Map<String, Entry> rep = new LinkedHashMap<String, Entry>();
        Map<String, Integer> groupN = new LinkedHashMap<String, Integer>();
        for (Entry e : matched) {
            String k = normalizedDupKey(e);
            if (!rep.containsKey(k)) rep.put(k, e);
            Integer n = groupN.get(k);
            groupN.put(k, n == null ? 1 : n + 1);
        }
        List<Entry> groups = new ArrayList<Entry>(rep.values());
        int pages = (groups.size() + pageSize - 1) / pageSize;
        if (page > pages) {
            notes.add("page=" + page + " 超总页数 " + pages
                    + "，已按最后一页");
            page = pages;
        }
        int from = (page - 1) * pageSize;
        int to = Math.min(groups.size(), from + pageSize);
        sb.append(filter).append("\n共 ").append(matched.size())
                .append(" 条命中，重复合并后 ").append(groups.size())
                .append(" 组，本页 ").append(to - from)
                .append(" 组，第 ").append(page).append("/")
                .append(pages).append(" 页（page_size=")
                .append(pageSize).append("，上限 ")
                .append(SEARCH_PAGE_SIZE_MAX).append("）:");
        for (int i = from; i < to; i++) {
            Entry e = groups.get(i);
            int n = groupN.get(normalizedDupKey(e));
            String line = "\n#" + e.id + " " + e.method + " "
                    + denoiseUrl(e.url.isEmpty()
                            ? "https://" + e.host + e.path : e.url)
                    + " -> " + (e.status == 0 ? "(无状态码)" : e.status)
                    + (e.time.isEmpty() ? "" : " " + e.time)
                    + (n > 1 ? " ×" + n + "（重复合并）" : "");
            sb.append(capText(line, 340));
        }
        if (page < pages)
            sb.append("\n还有下一页：page=").append(page + 1)
                    .append(" 继续（本页未展示其余 ")
                    .append(groups.size() - to).append(" 组）");
        sb.append("\n只给 id/方法/域名路径/状态/时间，不回完整头/正文；"
                + "取单条完整内容用 capture_get id。");
        if (!notes.isEmpty()) sb.append("\n注: ").append(join(notes, "；"));
        return sb.toString();
    }

    /**
     * capture_get：id/ids（上限 5）取完整内容，URL 解码+埋点折叠，
     * 正文单条 ≤4000 字明示截断原长，id 不存在明示，只读不改文件。
     */
    public static String captureGetText(ImportResult r, CaptureFileRef f,
            List<Integer> ids) {
        StringBuilder sb = new StringBuilder(fileHead(f, r));
        if (ids == null || ids.isEmpty())
            return sb.append("capture_get 缺 id/ids，未取任何条目；"
                    + "先 capture_search 拿 id。").toString();
        List<Integer> want = new ArrayList<Integer>();
        List<String> notes = new ArrayList<String>();
        for (Integer id : ids) {
            if (id == null) continue;
            if (want.contains(id)) {
                notes.add("id " + id + " 重复，已去重");
                continue;
            }
            want.add(id);
        }
        if (want.size() > GET_IDS_MAX) {
            notes.add("ids 共 " + want.size() + " 个超上限 " + GET_IDS_MAX
                    + "，只取前 " + GET_IDS_MAX + " 个，其余 "
                    + want.subList(GET_IDS_MAX, want.size())
                    + " 未取，请分批");
            want = new ArrayList<Integer>(
                    want.subList(0, GET_IDS_MAX));
        }
        Map<Integer, Entry> byId = new LinkedHashMap<Integer, Entry>();
        for (Entry e : r.entries) byId.put(e.id, e);
        Map<Integer, Integer> dups = dupCounts(r.entries);
        sb.append("取 ").append(want.size()).append(" 条（上限 ")
                .append(GET_IDS_MAX).append("，正文单条上限 ")
                .append(GET_BODY_MAX_CHARS).append(" 字）:");
        List<Integer> omitted = new ArrayList<Integer>();
        for (int idx = 0; idx < want.size(); idx++) {
            int id = want.get(idx);
            Entry e = byId.get(id);
            StringBuilder one = new StringBuilder();
            if (e == null) {
                one.append("\n--- #").append(id)
                        .append(" 不存在（文件共 ")
                        .append(r.entries.size())
                        .append(" 条，id 范围 1..")
                        .append(r.entries.size()).append("）---");
            } else {
                one.append("\n--- #").append(e.id).append(' ')
                        .append(e.method).append(' ')
                        .append(denoiseUrl(e.url.isEmpty()
                                ? "https://" + e.host + e.path : e.url))
                        .append(" ---");
                one.append("\n状态: ").append(e.status == 0
                                ? "(无状态码)" : e.status)
                        .append(" 时间: ").append(e.time.isEmpty()
                                ? "(无)" : e.time)
                        .append(" 次数: ").append(e.count);
                int dup = dups.containsKey(e.id) ? dups.get(e.id) : 1;
                if (dup > 1)
                    one.append(" 重复合并: 本条为代表，全文件同归一请求 ×")
                            .append(dup);
                if (MODE_PUBLIC.equals(r.mode)) {
                    one.append("\n请求头名: ").append(e.headerNames.isEmpty()
                            ? "(无)" : join(e.headerNames, ", "))
                            .append("\n（公开版脱敏：无请求/响应头值、无正文、"
                                    + "query 已去掉）");
                } else {
                    appendHeaders(one, "请求头", e.headerValues);
                    appendHeaders(one, "响应头", e.responseHeaderValues);
                    String req = denoiseBody(e.requestBody);
                    String resp = denoiseBody(e.responseBody);
                    int respReserve = Math.min(resp.length(),
                            GET_BODY_MAX_CHARS / 2);
                    int reqShow = Math.min(req.length(),
                            GET_BODY_MAX_CHARS - respReserve);
                    int respShow = Math.min(resp.length(),
                            GET_BODY_MAX_CHARS - reqShow);
                    appendBody(one, "请求正文", req, reqShow,
                            e.requestBody.length());
                    appendBody(one, "响应正文", resp, respShow,
                            e.responseBody.length());
                    if (req.isEmpty() && resp.isEmpty())
                        one.append("\n正文: (无)");
                }
            }
            if (sb.length() + one.length() > GET_TOTAL_MAX_CHARS
                    && idx > 0) {
                for (int j = idx; j < want.size(); j++)
                    omitted.add(want.get(j));
                break;
            }
            sb.append(one);
        }
        if (!omitted.isEmpty())
            sb.append("\n…总返回封顶 ").append(GET_TOTAL_MAX_CHARS)
                    .append(" 字，id ").append(omitted)
                    .append(" 未展示，请分批 capture_get");
        if (!notes.isEmpty()) sb.append("\n注: ").append(join(notes, "；"));
        return sb.toString();
    }

    private static void appendHeaders(StringBuilder sb, String label,
            Map<String, String> headers) {
        if (headers == null || headers.isEmpty()) return;
        sb.append("\n").append(label).append(":");
        int n = 0;
        for (Map.Entry<String, String> kv : headers.entrySet()) {
            if (n >= 30) {
                sb.append("\n  …其余 ").append(headers.size() - 30)
                        .append(" 个").append(label)
                        .append("未展示（封顶 30）");
                break;
            }
            sb.append("\n  ").append(capText(kv.getKey(), 80))
                    .append(": ").append(foldLongValue(kv.getValue()));
            n++;
        }
    }

    private static void appendBody(StringBuilder sb, String label,
            String denoised, int show, int originalLen) {
        if (denoised.isEmpty()) return;
        sb.append("\n").append(label).append("（去噪后 ")
                .append(denoised.length()).append(" 字，原文 ")
                .append(originalLen).append(" 字）:\n")
                .append(denoised.substring(0,
                        Math.min(show, denoised.length())));
        if (show < denoised.length())
            sb.append("\n…").append(label).append("已截断：展示前 ")
                    .append(show).append(" 字，去噪后原长 ")
                    .append(denoised.length())
                    .append(" 字（正文单条封顶 ")
                    .append(GET_BODY_MAX_CHARS).append(" 字）");
    }

    // ------------------------------------------------- 服务器拉取抓包 v5.3.2（令牌可选）
    // 通道约定（ProxyPin 上传 / 工坊拉取统一）：中转站条目
    // name 以 capture- 开头 .json 结尾、title 以 [capture] 开头、
    // note 含 tag=capture-v1 与 targetPackage=<包名>。
    // P0（v5.3.1）：令牌只走请求头 X-Capture-Token，绝不进 URL query
    // （URL 会进日志/历史）。v5.3.2 令牌可选：空令牌不拒绝、不报错，
    // 直接拉取（服务端已恢复免口令）；填了才带 header，401/403 明示。
    // 服务器地址仍必填、无硬编码默认（公开版不带域名），用户在设置里
    // 填、令牌只存本机设置，不硬编码、不进日志。
    // 拉取两阶段：下载+校验后只出预览摘要（条目 ID/作者/包名/
    // 条数/大小/时间），用户确认才导入分析，取消不导入。
    // 身份口径：作者只认条目 author，包名只认抓包 schema 内
    // targetPackage；note 是上传者自由文本，只能交叉核对——
    // note author 不一致忽略并警告，note 包名与 schema 包名
    // 不一致直接拒绝导入（防冒充/误标），schema 无包名时 note
    // 包名不自动采用（只警告，以页面填写为准）。
    // 接口：GET {base}/api/items、GET {base}/api/download?id=<id>，
    // 两者均带 X-Capture-Token header。纯逻辑在此，网络/存储在
    // MainActivity 桥接层。

    /** 无硬编码默认服务器：空=未设置，用户在抓包页设置里填。 */
    public static final String DEFAULT_SERVER_BASE = "";
    public static final String CAPTURE_TOKEN_HEADER = "X-Capture-Token";
    public static final String CAPTURE_TAG = "tag=capture-v1";
    /** 下载上限：导入上限 8M 字，字节给 16MB 余量，超限拒绝不截断。 */
    public static final int MAX_DOWNLOAD_BYTES = 16 * 1024 * 1024;
    public static final int MAX_ITEMS_BYTES = 4 * 1024 * 1024;

    public static class HubItem {
        public String id = "", name = "", sha256 = "", title = "";
        public String author = "", parent = "", note = "", time = "";
        public long size = -1;
    }

    /** 规范化服务器地址：空=未设置（返回 ""，无硬编码默认）；
     *  无 scheme 补 https://；去尾斜杠；只接受 http/https 且须有
     *  主机名，非法抛 IllegalArgumentException。 */
    public static String normalizeServerBase(String raw) {
        String s = trim(raw);
        if (s.isEmpty()) return "";
        if (s.indexOf("://") < 0) s = "https://" + s;
        String low = s.toLowerCase(Locale.US);
        if (!low.startsWith("https://") && !low.startsWith("http://"))
            throw new IllegalArgumentException(
                    "服务器地址只支持 http/https：" + s);
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        String rest = s.substring(s.indexOf("://") + 3);
        String host = rest.split("/")[0];
        if (host.isEmpty() || host.indexOf(' ') >= 0
                || host.indexOf('?') >= 0 || host.indexOf('#') >= 0)
            throw new IllegalArgumentException("服务器地址不合法：" + raw);
        // 地址里不许带查询/片段（接口路径由工坊拼）
        if (s.indexOf('?') >= 0 || s.indexOf('#') >= 0)
            throw new IllegalArgumentException(
                    "服务器地址不要带 ? 或 # 后缀：" + raw);
        return s;
    }

    private static String requireServerBase(String base) {
        String b = normalizeServerBase(base);
        if (b.isEmpty())
            throw new IllegalArgumentException(
                    "还没设置服务器地址：在抓包页填服务器地址并保存后再拉取");
        return b;
    }

    public static String hubItemsUrl(String base) {
        return requireServerBase(base) + "/api/items";
    }

    /** 条目 ID 白名单：服务器条目 id 只允许字母/数字/._- 且不含
     *  ..、不以 . 开头。防伪造条目 id 拼 URL 注入查询参数、拼路径
     *  穿越、拼前端 onclick 注入 JS（H4）。 */
    public static boolean validHubItemId(String id) {
        String t = trim(id);
        return t.length() >= 1 && t.length() <= 64
                && t.matches("[A-Za-z0-9][A-Za-z0-9._-]*")
                && !t.contains("..");
    }

    /** 下载 URL 只带条目 ID，令牌走 X-Capture-Token header，不进 URL。
     *  ID 先过白名单再编码，双保险。 */
    public static String hubDownloadUrl(String base, String id) {
        if (!validHubItemId(id))
            throw new IllegalArgumentException(
                    "条目 ID 不合法（只允许字母/数字/._-），已拒绝拼下载地址");
        return requireServerBase(base) + "/api/download?id="
                + urlEncode(trim(id));
    }

    /** 抓包通道请求头：令牌可选——空令牌返回空表不发 header、照常
     *  拉取不拒绝；填了只放 X-Capture-Token header（列表/下载都带）；
     *  令牌含 CR/LF 拒绝（防 header 注入）。 */
    public static Map<String, String> captureTokenHeaders(String token) {
        Map<String, String> h = new LinkedHashMap<String, String>();
        String t = trim(token);
        if (t.isEmpty()) return h;
        if (t.indexOf('\r') >= 0 || t.indexOf('\n') >= 0)
            throw new IllegalArgumentException("令牌含非法换行，已拒绝发送");
        h.put(CAPTURE_TOKEN_HEADER, t);
        return h;
    }

    static String urlEncode(String s) {
        try {
            return java.net.URLEncoder.encode(nz(s), "UTF-8")
                    .replace("+", "%20");
        } catch (Exception e) {
            throw new IllegalStateException("URL 编码不可用", e);
        }
    }

    /** 解析 GET /api/items 响应 {items:[{id,name,size,sha256,title,
     *  author,parent,note,time}]}。结构不对抛 IllegalArgumentException。 */
    @SuppressWarnings("unchecked")
    public static List<HubItem> parseHubItems(String json) {
        Object root;
        try { root = Json.parse(nz(json)); }
        catch (Exception e) {
            throw new IllegalArgumentException(
                    "服务器条目列表不是合法 JSON：" + e.getMessage());
        }
        if (!(root instanceof Map))
            throw new IllegalArgumentException(
                    "服务器条目列表格式不对（期望 {items:[...]}）");
        Object items = ((Map<String, Object>) root).get("items");
        if (!(items instanceof List))
            throw new IllegalArgumentException(
                    "服务器条目列表缺 items 数组（接口可能变了）");
        List<HubItem> out = new ArrayList<HubItem>();
        for (Object o : (List<Object>) items) {
            if (!(o instanceof Map)) continue;
            Map<String, Object> m = (Map<String, Object>) o;
            HubItem it = new HubItem();
            it.id = trim(str(m.get("id")));
            it.name = trim(str(m.get("name")));
            it.sha256 = lower(str(m.get("sha256")));
            it.title = str(m.get("title"));
            it.author = str(m.get("author"));
            it.parent = str(m.get("parent"));
            it.note = str(m.get("note"));
            it.time = trim(str(m.get("time")));
            Object sz = m.get("size");
            it.size = sz instanceof Number ? ((Number) sz).longValue()
                    : parseLong(str(sz), -1);
            if (validHubItemId(it.id)) out.add(it);
        }
        return out;
    }

    private static long parseLong(String s, long dflt) {
        try { return Long.parseLong(trim(s)); }
        catch (Exception e) { return dflt; }
    }

    /** 通道标记判定：三标记齐全才算抓包条目，防误拉源码/日志等其它条目。 */
    public static boolean isCaptureItem(HubItem it) {
        if (it == null) return false;
        String name = lower(it.name);
        return name.startsWith("capture-") && name.endsWith(".json")
                && trim(it.title).startsWith("[capture]")
                && nz(it.note).contains(CAPTURE_TAG);
    }

    /** time 比较：纯数字按数值（秒/毫秒 epoch），否则按字符串（ISO 时间
     *  字典序即时间序）；空 time 最旧。 */
    static int compareHubTime(String a, String b) {
        String x = trim(a), y = trim(b);
        if (x.isEmpty() || y.isEmpty())
            return x.isEmpty() ? (y.isEmpty() ? 0 : -1) : 1;
        Double dx = tryNumber(x), dy = tryNumber(y);
        if (dx != null && dy != null) return dx.compareTo(dy);
        return x.compareTo(y);
    }

    private static Double tryNumber(String s) {
        try {
            // 只认纯数字（含小数），ISO 日期串不误判
            if (!s.matches("-?\\d+(\\.\\d+)?")) return null;
            return Double.valueOf(s);
        } catch (Exception e) { return null; }
    }

    /** 按标记过滤后取 time 最新一条；无符合条目返回 null。 */
    public static HubItem pickLatestCapture(List<HubItem> items) {
        HubItem best = null;
        if (items != null)
            for (HubItem it : items) {
                if (!isCaptureItem(it)) continue;
                if (best == null
                        || compareHubTime(it.time, best.time) > 0)
                    best = it;
            }
        return best;
    }

    /** 按条目 ID 精确找（兜底拉取，不要求带抓包标记）；找不到 null。 */
    public static HubItem findHubItemById(List<HubItem> items, String id) {
        String want = trim(id);
        if (want.isEmpty() || items == null) return null;
        for (HubItem it : items)
            if (want.equals(it.id)) return it;
        return null;
    }

    /** 从 note 里取 targetPackage=<包名>（到空白/;/, 为止），没有返回 ""。 */
    public static String targetPackageFromNote(String note) {
        String n = nz(note);
        int i = n.indexOf("targetPackage=");
        if (i < 0) return "";
        String rest = n.substring(i + "targetPackage=".length()).trim();
        int end = rest.length();
        for (int k = 0; k < rest.length(); k++) {
            char c = rest.charAt(k);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r'
                    || c == ';' || c == ',' || c == '，') { end = k; break; }
        }
        return rest.substring(0, end).trim();
    }

    /** 从 note 里取 author=<作者>（仅交叉核对，永不覆盖条目 author）。 */
    public static String authorFromNote(String note) {
        String n = nz(note);
        int i = n.indexOf("author=");
        if (i < 0) return "";
        String rest = n.substring(i + "author=".length()).trim();
        int end = rest.length();
        for (int k = 0; k < rest.length(); k++) {
            char c = rest.charAt(k);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r'
                    || c == ';' || c == ',' || c == '，') { end = k; break; }
        }
        return rest.substring(0, end).trim();
    }

    /** 拉取预览摘要：确认前展示，不导入、不进分析会话。 */
    public static class PullPreview {
        public String itemId = "", itemName = "", author = "";
        public String schemaPackage = "", notePackage = "";
        public String effectivePackage = "", time = "";
        public int entryCount = -1;
        public long size = -1;
        public boolean captureMarked = false, byId = false;
        public List<String> warnings = new ArrayList<String>();
        /** 非空=拒绝导入（确认也不能放行）。 */
        public String rejectReason = "";
    }

    /**
     * 构建预览并做身份校验（纯解析，不聚合候选、不改会话）：
     * 作者只认条目 author；包名只认 schema targetPackage（HAR 认
     * _targetPackage）；note author 不一致警告并忽略；note 包名与
     * schema 包名不一致拒绝；schema 无包名时 note 包名不采用、
     * 以页面填写为准并警告；页面包名与 schema 不一致警告且
     * schema 为准。抓包文本解析失败抛 IllegalArgumentException。
     */
    @SuppressWarnings("unchecked")
    public static PullPreview buildPullPreview(HubItem it,
            String captureText, String pagePkg, boolean byId) {
        if (it == null)
            throw new IllegalArgumentException("条目信息缺失，无法预览");
        PullPreview pv = new PullPreview();
        pv.itemId = it.id; pv.itemName = it.name;
        pv.author = trim(it.author);
        pv.time = it.time; pv.size = it.size;
        pv.captureMarked = isCaptureItem(it); pv.byId = byId;
        pv.notePackage = targetPackageFromNote(it.note);
        String noteAuthor = authorFromNote(it.note);
        if (!noteAuthor.isEmpty() && !noteAuthor.equals(pv.author))
            pv.warnings.add("note 声称 author=" + noteAuthor
                    + " 与条目 author=" + (pv.author.isEmpty()
                        ? "(空)" : pv.author)
                    + " 不一致，已忽略 note，以条目 author 为准");
        Object rootObj;
        try { rootObj = Json.parse(nz(captureText)); }
        catch (Exception e) {
            throw new IllegalArgumentException(
                    "抓包内容不是合法 JSON：" + e.getMessage());
        }
        if (!(rootObj instanceof Map))
            throw new IllegalArgumentException("抓包 JSON 根须为对象");
        Map<String, Object> root = (Map<String, Object>) rootObj;
        Object log = root.get("log");
        if (log instanceof Map) {
            Map<String, Object> lm = (Map<String, Object>) log;
            pv.schemaPackage = trim(str(lm.get("_targetPackage")));
            if (pv.schemaPackage.isEmpty())
                pv.schemaPackage = trim(str(root.get("_targetPackage")));
            Object es = lm.get("entries");
            pv.entryCount = es instanceof List
                    ? ((List<Object>) es).size() : -1;
        } else {
            pv.schemaPackage = trim(str(root.get("targetPackage")));
            Object es = root.get("entries");
            pv.entryCount = es instanceof List
                    ? ((List<Object>) es).size() : -1;
        }
        if (pv.entryCount < 0)
            throw new IllegalArgumentException(
                    "抓包内容缺 entries 数组，无法预览/导入");
        String page = trim(pagePkg);
        if (!pv.schemaPackage.isEmpty()
                && !pv.notePackage.isEmpty()
                && !pv.schemaPackage.equals(pv.notePackage)) {
            pv.rejectReason = "note 包名 " + pv.notePackage
                    + " 与抓包 schema 包名 " + pv.schemaPackage
                    + " 不一致（note 不能覆盖/冒充 schema 包名），"
                    + "已拒绝导入，请核对条目来源";
        }
        if (pv.schemaPackage.isEmpty() && !pv.notePackage.isEmpty())
            pv.warnings.add("抓包 schema 无包名，note 声称包名 "
                    + pv.notePackage + " 未自动采用（note 不可信），"
                    + "以页面填写为准");
        if (!pv.schemaPackage.isEmpty() && !page.isEmpty()
                && !pv.schemaPackage.equals(page))
            pv.warnings.add("页面填写包名 " + page
                    + " 与抓包 schema 包名 " + pv.schemaPackage
                    + " 不一致，以 schema 包名为准");
        pv.effectivePackage = !pv.schemaPackage.isEmpty()
                ? pv.schemaPackage : page;
        if (pv.effectivePackage.isEmpty())
            pv.warnings.add("未确定目标包名：确认导入后域名规则可用，"
                    + "插件方案需先填目标包名");
        if (!pv.captureMarked)
            pv.warnings.add("该条目不带抓包标记（按 ID 兜底拉取），"
                    + "请确认拉对了");
        return pv;
    }

    public static Map<String, Object> pullPreviewToMap(PullPreview pv) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("needsConfirm", true);
        m.put("itemId", pv.itemId); m.put("itemName", pv.itemName);
        m.put("author", pv.author);
        m.put("schemaPackage", pv.schemaPackage);
        m.put("notePackage", pv.notePackage);
        m.put("effectivePackage", pv.effectivePackage);
        m.put("entryCount", pv.entryCount);
        m.put("itemSize", pv.size); m.put("itemTime", pv.time);
        m.put("captureMarked", pv.captureMarked);
        m.put("byId", pv.byId);
        m.put("warnings", pv.warnings);
        m.put("rejectReason", pv.rejectReason);
        m.put("sha256Verified", true);
        return m;
    }

    public static String sha256HexBytes(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(data == null ? new byte[0] : data);
            StringBuilder sb = new StringBuilder();
            for (byte b : d)
                sb.append(String.format(Locale.US, "%02x", b & 0xff));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("sha256 不可用", e);
        }
    }

    /** 下载内容校验：大小（条目有 size 时）+ sha256 必须与条目一致；
     *  条目没 sha256 无法校验也拒绝（不假报已校验）。通过返回 null，
     *  否则返回可直接给用户看的失败原因。 */
    public static String verifyHubDownload(HubItem it, byte[] data) {
        if (it == null) return "条目信息缺失，无法校验下载内容";
        if (data == null || data.length == 0)
            return "下载内容为空（条目 " + it.id + "），已拒绝导入";
        if (it.size > 0 && data.length != it.size)
            return "下载大小与条目不一致（实得 " + data.length
                    + " 字节，条目记录 " + it.size + " 字节），已拒绝导入";
        String want = lower(it.sha256);
        if (want.isEmpty())
            return "条目 " + it.id + " 没有 sha256 记录，无法校验完整性，"
                    + "已拒绝导入";
        String got = sha256HexBytes(data);
        if (!want.equals(got))
            return "下载内容 sha256 与条目不一致（条目 "
                    + want.substring(0, Math.min(16, want.length()))
                    + "…，实得 " + got.substring(0, 16)
                    + "…），文件可能损坏或被换，已拒绝导入";
        return null;
    }

    /** HTTP 失败口径：令牌错/无条目/其它分别明示，不笼统报网络错误。
     *  phase=列条目/下载。返回带 ERROR: 前缀的整句。 */
    public static String hubHttpError(String phase, int status,
            String itemId) {
        if (status == 401 || status == 403)
            return "ERROR: 服务器拒绝（HTTP " + status + "，" + phase
                    + "）：没权限（令牌可选：没填时该服务器可能要求令牌，"
                    + "填了检查是否填错），未导入";
        if (status == 404)
            return "ERROR: 服务器返回 404（" + phase + "）"
                    + (trim(itemId).isEmpty()
                        ? "：接口不存在，检查服务器地址"
                        : "：条目 " + trim(itemId) + " 不存在或已被删");
        if (status == 429)
            return "ERROR: 服务器限流（HTTP 429，" + phase + "），稍后再试";
        return "ERROR: 服务器返回 HTTP " + status + "（" + phase
                + "），拉取失败，未导入";
    }

    public static String hubNoCaptureError(int totalItems) {
        return "ERROR: 服务器上没有符合标记的抓包条目（共 " + totalItems
                + " 条；抓包条目须 name=capture-*.json、title 以 [capture] "
                + "开头、note 含 tag=capture-v1）。先在 ProxyPin 抓包并上传，"
                + "或填条目 ID 按 ID 拉取（若服务器要求令牌，填令牌后重试）";
    }

    public static String hubNoSuchIdError(String id, int totalItems) {
        return "ERROR: 服务器条目列表里没有 ID=" + trim(id) + "（共 "
                + totalItems + " 条），核对 ID 再试，未导入";
    }

    /** 把拉取元信息并进 captureImport 的成功 JSON（供 UI 明示来源条目）；
     *  importJson 非对象 JSON 时原样返回。 */
    public static String wrapPullResult(String importJson, HubItem it,
            boolean byId) {
        String s = trim(importJson);
        if (!s.startsWith("{") || !s.endsWith("}") || it == null)
            return importJson;
        Map<String, Object> pull = new LinkedHashMap<String, Object>();
        pull.put("itemId", it.id);
        pull.put("itemName", it.name);
        pull.put("itemTitle", it.title);
        pull.put("itemTime", it.time);
        pull.put("itemSize", it.size);
        pull.put("sha256Verified", true);
        pull.put("byId", byId);
        pull.put("captureMarked", isCaptureItem(it));
        pull.put("author", trim(it.author));
        pull.put("noteTargetPackage", targetPackageFromNote(it.note));
        pull.put("noteAuthorIgnored", authorFromNote(it.note));
        String inner = s.substring(1, s.length() - 1).trim();
        return "{" + (inner.isEmpty() ? "" : inner + ",")
                + "\"pull\":" + Json.write(pull) + "}";
    }

    // ---------------------------------------------------------------- 工具

    public static String sha256Hex(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format(Locale.US, "%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("sha256 不可用", e);
        }
    }

    static String[] splitUrl(String url) {
        String u = trim(url);
        int scheme = u.indexOf("://");
        String rest = scheme >= 0 ? u.substring(scheme + 3) : u;
        int slash = rest.indexOf('/');
        String host = slash >= 0 ? rest.substring(0, slash) : rest;
        String path = slash >= 0 ? rest.substring(slash) : "/";
        int at = host.lastIndexOf('@');
        if (at >= 0) host = host.substring(at + 1);
        int q = path.indexOf('?');
        // path 保留 query 供 personal 样本；模板化时再去
        return new String[]{lower(host), path};
    }

    private static int schemaVersionOf(Object sv) {
        if (sv instanceof Number) return ((Number) sv).intValue();
        String s = str(sv).trim();
        try {
            int dot = s.indexOf('.');
            return Integer.parseInt(dot > 0 ? s.substring(0, dot) : s);
        } catch (Exception e) {
            throw new IllegalArgumentException("schemaVersion 不合法: " + sv);
        }
    }

    static String str(Object o) { return o == null ? "" : String.valueOf(o); }
    static String trim(String s) { return s == null ? "" : s.trim(); }
    static String nz(String s) { return s == null ? "" : s; }
    static String lower(String s) {
        return s == null ? "" : s.trim().toLowerCase(Locale.US);
    }
    static String upper(String s, String dflt) {
        String t = trim(s);
        return t.isEmpty() ? dflt : t.toUpperCase(Locale.US);
    }
    static boolean bool(Object o) {
        if (o instanceof Boolean) return (Boolean) o;
        return o != null && "true".equalsIgnoreCase(String.valueOf(o).trim());
    }
    static int intOf(Object o, int dflt) {
        if (o instanceof Number) return ((Number) o).intValue();
        try { return Integer.parseInt(str(o).trim()); }
        catch (Exception e) { return dflt; }
    }
    static long longOf(Object o, long dflt) {
        if (o instanceof Number) return Math.round(((Number) o).doubleValue());
        try { return Math.round(Double.parseDouble(str(o).trim())); }
        catch (Exception e) { return dflt; }
    }
    static String join(List<String> list, String sep) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(sep);
            sb.append(list.get(i));
        }
        return sb.toString();
    }

    // ---------------------------------------------------------------- 最小 JSON

    /** 最小 JSON：解析（对象/数组/字符串/数字/布尔/null）+ 写出 + 规范化。 */
    public static final class Json {
        private final String s;
        private int pos;
        private Json(String s) { this.s = s; }

        public static Object parse(String text) {
            Json j = new Json(text == null ? "" : text);
            j.ws();
            Object v = j.value(0);
            j.ws();
            if (j.pos != j.s.length())
                throw new IllegalArgumentException(
                        "JSON 尾部有多余内容 @" + j.pos);
            return v;
        }

        private void ws() {
            while (pos < s.length() && " \t\r\n".indexOf(s.charAt(pos)) >= 0)
                pos++;
        }

        private Object value(int depth) {
            if (depth > 64)
                throw new IllegalArgumentException("JSON 嵌套过深");
            if (pos >= s.length())
                throw new IllegalArgumentException("JSON 意外结束");
            char c = s.charAt(pos);
            if (c == '{') return object(depth);
            if (c == '[') return array(depth);
            if (c == '"') return string();
            if (c == 't') { expect("true"); return Boolean.TRUE; }
            if (c == 'f') { expect("false"); return Boolean.FALSE; }
            if (c == 'n') { expect("null"); return null; }
            return number();
        }

        private void expect(String lit) {
            if (!s.startsWith(lit, pos))
                throw new IllegalArgumentException("JSON 字面量不合法 @" + pos);
            pos += lit.length();
        }

        private Map<String, Object> object(int depth) {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            pos++; ws();
            if (pos < s.length() && s.charAt(pos) == '}') { pos++; return m; }
            while (true) {
                ws();
                if (pos >= s.length() || s.charAt(pos) != '"')
                    throw new IllegalArgumentException("JSON 对象键须为字符串 @" + pos);
                String k = string();
                ws();
                if (pos >= s.length() || s.charAt(pos) != ':')
                    throw new IllegalArgumentException("JSON 对象缺冒号 @" + pos);
                pos++; ws();
                m.put(k, value(depth + 1));
                ws();
                if (pos >= s.length())
                    throw new IllegalArgumentException("JSON 对象未结束");
                char c = s.charAt(pos++);
                if (c == '}') return m;
                if (c != ',')
                    throw new IllegalArgumentException("JSON 对象分隔不合法 @" + pos);
            }
        }

        private List<Object> array(int depth) {
            List<Object> list = new ArrayList<Object>();
            pos++; ws();
            if (pos < s.length() && s.charAt(pos) == ']') { pos++; return list; }
            while (true) {
                ws();
                list.add(value(depth + 1));
                ws();
                if (pos >= s.length())
                    throw new IllegalArgumentException("JSON 数组未结束");
                char c = s.charAt(pos++);
                if (c == ']') return list;
                if (c != ',')
                    throw new IllegalArgumentException("JSON 数组分隔不合法 @" + pos);
            }
        }

        private String string() {
            StringBuilder sb = new StringBuilder();
            pos++; // opening quote
            while (pos < s.length()) {
                char c = s.charAt(pos++);
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    if (pos >= s.length()) break;
                    char e = s.charAt(pos++);
                    switch (e) {
                        case '"': sb.append('"'); break;
                        case '\\': sb.append('\\'); break;
                        case '/': sb.append('/'); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case 'u':
                            if (pos + 4 > s.length())
                                throw new IllegalArgumentException("JSON \\u 不完整");
                            sb.append((char) Integer.parseInt(
                                    s.substring(pos, pos + 4), 16));
                            pos += 4;
                            break;
                        default:
                            throw new IllegalArgumentException(
                                    "JSON 转义不合法 \\" + e);
                    }
                } else sb.append(c);
            }
            throw new IllegalArgumentException("JSON 字符串未结束");
        }

        private Number number() {
            int start = pos;
            while (pos < s.length()
                    && "-+0123456789.eE".indexOf(s.charAt(pos)) >= 0) pos++;
            if (start == pos)
                throw new IllegalArgumentException("JSON 值不合法 @" + pos);
            String n = s.substring(start, pos);
            try {
                if (n.indexOf('.') < 0 && n.indexOf('e') < 0
                        && n.indexOf('E') < 0)
                    return Long.parseLong(n);
                return Double.parseDouble(n);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("JSON 数字不合法: " + n);
            }
        }

        public static String write(Object o) {
            StringBuilder sb = new StringBuilder();
            writeInto(o, sb, false);
            return sb.toString();
        }

        /** 规范化：键排序、紧凑、整数化数字。哈希口径。 */
        public static String canonical(Object o) {
            StringBuilder sb = new StringBuilder();
            writeInto(o, sb, true);
            return sb.toString();
        }

        private static void writeInto(Object o, StringBuilder sb,
                boolean canonical) {
            if (o == null) { sb.append("null"); return; }
            if (o instanceof String) { quote((String) o, sb); return; }
            if (o instanceof Boolean) { sb.append(o); return; }
            if (o instanceof Number) {
                double d = ((Number) o).doubleValue();
                if (d == Math.floor(d) && !Double.isInfinite(d)
                        && Math.abs(d) < 1e15)
                    sb.append(Long.toString((long) d));
                else sb.append(o.toString());
                return;
            }
            if (o instanceof Map) {
                Map<?, ?> m = (Map<?, ?>) o;
                Map<String, Object> sorted = canonical
                        ? new TreeMap<String, Object>() : null;
                sb.append('{');
                boolean first = true;
                if (canonical) {
                    for (Map.Entry<?, ?> e : m.entrySet())
                        sorted.put(String.valueOf(e.getKey()), e.getValue());
                    for (Map.Entry<String, Object> e : sorted.entrySet()) {
                        if (!first) sb.append(',');
                        first = false;
                        quote(e.getKey(), sb); sb.append(':');
                        writeInto(e.getValue(), sb, true);
                    }
                } else {
                    for (Map.Entry<?, ?> e : m.entrySet()) {
                        if (!first) sb.append(',');
                        first = false;
                        quote(String.valueOf(e.getKey()), sb); sb.append(':');
                        writeInto(e.getValue(), sb, false);
                    }
                }
                sb.append('}');
                return;
            }
            if (o instanceof List) {
                sb.append('[');
                boolean first = true;
                for (Object item : (List<?>) o) {
                    if (!first) sb.append(',');
                    first = false;
                    writeInto(item, sb, canonical);
                }
                sb.append(']');
                return;
            }
            quote(String.valueOf(o), sb);
        }

        private static void quote(String s, StringBuilder sb) {
            sb.append('"');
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
                        if (c < 0x20)
                            sb.append(String.format(Locale.US, "\\u%04x", (int) c));
                        else sb.append(c);
                }
            }
            sb.append('"');
        }
    }
}
