package com.lvmancang.apkaistudio;

import java.util.ArrayList;
import java.util.List;

/**
 * 悬浮窗录制引擎（纯逻辑，无 Android 依赖，桌面可测，v5.1.0）。
 *
 * 双信号录制（LSPosed 主信号）+ 意图状态机 + 分级生成，宁可停下
 * 不乱点：选择器四维评分（唯一/稳定/语义/位置最后），低置信步
 * 默认禁用，影子试跑只描边，命中多/零停步，版本指纹不一致降级。
 * 密码文本永不入事件（sanitize 双查：注入层与导入端）。
 */
public final class RecordEngine {
    private RecordEngine() {}

    public static final int MAX_EVENTS = 500;
    public static final int TEXT_CAP = 40;
    public static final int SCORE_HIGH = 70;
    public static final int SCORE_MEDIUM = 45;
    public static final long DEFAULT_TIMEOUT_MS = 8000L;

    /** 录制事件：click/activity/mark/visibility/text/touch */
    public static final class Event {
        public String kind = "";        // click/activity/mark/touch/visibility
        public String activity = "";    // 发生时 Activity 类名
        public String idName = "";      // 资源 id 名（无则空）
        public String text = "";        // 控件文本（截断；密码永空）
        public String desc = "";        // contentDescription
        public String cls = "";         // 控件类名
        public String path = "";        // 控件树路径（类名链+下标）
        public String container = "";   // 列表容器指纹（容器类+id）
        public int x = -1, y = -1;      // 屏幕坐标（位置兜底，最后用）
        public int sameNameCount = 1;   // 同屏同 id/同文本计数（唯一性）
        public boolean sameNameUnknown = false; // 唯一性扫描截断，计数不完整
        public boolean password = false;
        public boolean flutter = false; // Flutter/自绘面（低置信）
        public long t = 0;              // 相对录制开始 ms
    }

    /** 选择器：四维评分的载体。 */
    public static final class Selector {
        public String idName = "", text = "", desc = "", cls = "";
        public String path = "", container = "";
        public int x = -1, y = -1;
        public int score = 0;
        public boolean uniqueUnknown = false; // 唯一性未确认（扫描截断）
        public String confidence() {
            return score >= SCORE_HIGH ? "high"
                    : score >= SCORE_MEDIUM ? "medium" : "low";
        }
    }

    /** 状态机一步：触发+选择器+动作+成功判据+超时。 */
    public static final class Step {
        public int idx = 0;
        public String action = "click"; // hide/click/wait
        public String triggerActivity = ""; // 空=任意界面（动态扫描）
        public Selector selector = new Selector();
        public boolean enabled = true;
        public boolean dynamic = false; // 动态扫描重复执行（广告关闭/隐藏），不进 click 链指针
        public long timeoutMs = DEFAULT_TIMEOUT_MS;
        public String success = "";     // 成功判据描述
        public String hookHint = "";    // 二级 Hook 模板建议（只建议）
    }

    public static final class RuleSet {
        public String pkg = "";
        public long versionCode = -1;   // 版本指纹（-1=未知）
        public boolean shadow = true;   // 影子试跑默认开
        public List<Step> steps = new ArrayList<Step>();
    }

    // ---------- 脱敏 ----------
    /** 密码判定：inputType 密码变体或类名/id 含 password（保守）。 */
    public static boolean isPasswordField(int inputType, String cls,
                                          String idName) {
        int variation = inputType & 0x00000ff0;
        // TYPE_TEXT_VARIATION_PASSWORD=0x80, WEB_PASSWORD=0xe0,
        // NUMBER_PASSWORD=0x10
        if (variation == 0x80 || variation == 0xe0 || variation == 0x10)
            return true;
        String s = ((cls == null ? "" : cls) + " "
                + (idName == null ? "" : idName)).toLowerCase();
        return s.contains("password") || s.contains("passwd");
    }

    /** 事件脱敏：密码文本/描述清空，普通文本截断。返回同一事件。 */
    public static Event sanitize(Event e) {
        if (e == null) return null;
        if (e.password) { e.text = ""; e.desc = ""; }
        e.text = cap(e.text, TEXT_CAP);
        e.desc = cap(e.desc, TEXT_CAP);
        e.idName = cap(e.idName, 80);
        e.cls = cap(e.cls, 120);
        e.activity = cap(e.activity, 120);
        e.path = cap(e.path, 300);
        e.container = cap(e.container, 120);
        return e;
    }

    static String cap(String s, int n) {
        if (s == null) return "";
        s = s.replace('\n', ' ').replace('\r', ' ').replace('\t', ' ');
        return s.length() > n ? s.substring(0, n) : s;
    }

    /** Flutter/自绘面判定：类名含 flutter/FlutterView/SurfaceView 画布。 */
    public static boolean isFlutterSurface(String cls, String activity) {
        String s = ((cls == null ? "" : cls) + " "
                + (activity == null ? "" : activity)).toLowerCase();
        return s.contains("flutter") || s.contains("io.flutter");
    }

    // ---------- 选择器四维评分 ----------
    /**
     * 四维评分 0-100：唯一性（同名计数惩罚）/稳定性（id>路径>位置）/
     * 语义（文本/描述）/位置（最后，权重最低）。
     * 无 id 无文本无描述只有位置：封顶 low（<45），不自动执行。
     * Flutter 面：封顶 low，须用户确认。
     */
    public static Selector selectorOf(Event e) {
        Selector s = new Selector();
        if (e == null) return s;
        s.idName = nz(e.idName); s.text = nz(e.text); s.desc = nz(e.desc);
        s.cls = nz(e.cls); s.path = nz(e.path); s.container = nz(e.container);
        s.x = e.x; s.y = e.y;
        s.uniqueUnknown = e.sameNameUnknown;
        int score = 0;
        boolean hasId = !s.idName.isEmpty();
        boolean hasText = !s.text.isEmpty();
        boolean hasDesc = !s.desc.isEmpty();
        // 稳定性：id 名最稳，路径次之，容器指纹加分
        if (hasId) score += 40;
        if (!s.path.isEmpty()) score += 10;
        if (!s.container.isEmpty()) score += 8;
        if (!s.cls.isEmpty()) score += 5;
        // 语义：文本/描述
        if (hasText) score += 25;
        if (hasDesc) score += 20;
        // 位置：最后兜底，权重最低
        if (s.x >= 0 && s.y >= 0) score += 5;
        // 唯一性惩罚：同屏同名越多越不可靠
        int same = Math.max(1, e.sameNameCount);
        if (same > 1) score -= Math.min(35, (same - 1) * 12);
        // 动态文本（纯数字/时间/金额）语义不稳
        if (hasText && isDynamicText(s.text)) score -= 15;
        if (!hasId && !hasText && !hasDesc)
            score = Math.min(score, SCORE_MEDIUM - 10); // 只有位置封顶 low
        if (e.flutter || isFlutterSurface(e.cls, e.activity))
            score = Math.min(score, SCORE_MEDIUM - 5);  // Flutter 低置信
        if (e.password) score = Math.min(score, SCORE_MEDIUM - 5);
        // 唯一性扫描截断：计数可能漏同名控件，不得静默当唯一给高分
        if (s.uniqueUnknown) score = Math.min(score, SCORE_HIGH - 1);
        s.score = Math.max(0, Math.min(100, score));
        return s;
    }

    /** 动态文本：纯数字/带单位数字/时间，作选择器不稳定。 */
    public static boolean isDynamicText(String t) {
        if (t == null) return false;
        String s = t.trim();
        if (s.isEmpty()) return false;
        return s.matches("[0-9]+([.:][0-9]+)?")
                || s.matches("[0-9]+\\s*(秒|分|元|%|s|m)")
                || s.matches(".*[0-9]{4}[-/][0-9]{1,2}[-/][0-9]{1,2}.*");
    }

    /** 动态广告模式：文本/描述/id 含广告关闭类关键词。 */
    public static boolean isAdPattern(Event e) {
        if (e == null) return false;
        String s = (nz(e.text) + " " + nz(e.desc) + " " + nz(e.idName))
                .toLowerCase();
        String[] kw = {"广告", "跳过", "关闭广告", "ad_close", "close_ad",
                "skip_ad", "splash", "开屏", "弹窗", "popup", "banner",
                "reward_ad", "interstitial"};
        for (String k : kw) if (s.contains(k)) return true;
        return false;
    }

    /**
     * 关闭/跳过类控件（P1-1）：这类按钮的意图是点它关广告，
     * 生成 hide 只会藏掉按钮本身、广告还在，必须生成 click。
     * id 按分段匹配 close/skip/cancel，避免 enclosed 之类误判。
     */
    public static boolean isCloseSkipPattern(Event e) {
        if (e == null) return false;
        String s = (nz(e.text) + " " + nz(e.desc)).toLowerCase();
        String[] kw = {"跳过", "关闭", "取消", "skip", "close", "cancel",
                "\u00d7", "\u2715", "\u2716"};
        for (String k : kw) if (s.contains(k)) return true;
        for (String seg : nz(e.idName).toLowerCase().split("[^a-z]+")) {
            if ("close".equals(seg) || "skip".equals(seg)
                    || "cancel".equals(seg)) return true;
        }
        return false;
    }

    /** 列表条目指纹：容器+条目文本/描述，不用裸下标。 */
    public static String listFingerprint(Event e) {
        if (e == null || nz(e.container).isEmpty()) return "";
        String key = !nz(e.text).isEmpty() ? e.text : nz(e.desc);
        return e.container + "#" + key;
    }

    // ---------- 意图状态机生成 ----------
    /**
     * 事件序列 → 规则集（一级声明式）。
     * - mark 事件：标记前最后一个 click 控件意图=hide（隐藏广告/弹窗），
     *   trigger=任意界面持续扫描（动态出现也能藏），且撤掉该 click 步
     *   （标记=藏它，不是回放点击它）；但关闭/跳过类按钮标记后仍是
     *   click（P1-1：藏关闭按钮关不掉广告）。
     * - 广告模式 click：关闭/跳过类生成动态 click（自动点关闭/跳过），
     *   广告本体（banner/弹窗容器等）生成 hide 动态规则。
     * - 普通 click：click 步骤链，trigger=当时 Activity，
     *   success=下一步 Activity（若有跳转）或控件消失/出现描述。
     * - touch（无控件命中，Flutter/自绘）：click 低置信步，默认禁用。
     * 低置信（<45）步 enabled=false，须用户确认；shadow 默认开。
     */
    public static RuleSet generate(String pkg, long versionCode,
                                   List<Event> events) {
        RuleSet rs = new RuleSet();
        rs.pkg = nz(pkg);
        rs.versionCode = versionCode;
        rs.shadow = true;
        if (events == null) return rs;
        List<Event> ev = new ArrayList<Event>();
        for (Event e : events) {
            if (e == null) continue;
            ev.add(sanitize(copy(e)));
            if (ev.size() >= MAX_EVENTS) break;
        }
        Event lastClick = null;
        Step lastClickStep = null;
        java.util.Set<String> dynamicKeys = new java.util.HashSet<String>();
        for (int i = 0; i < ev.size(); i++) {
            Event e = ev.get(i);
            if ("mark".equals(e.kind)) {
                if (lastClick != null) {
                    if (!isCloseSkipPattern(lastClick)) {
                        Step st = hideStep(lastClick);
                        String key = st.action + "|" + selectorKey(st.selector);
                        if (dynamicKeys.add(key)) rs.steps.add(st);
                        // 标记=隐藏该控件，撤掉先前生成的 click 步，
                        // 否则正式执行会先回放点击广告再隐藏。
                        if (lastClickStep != null) rs.steps.remove(lastClickStep);
                    }
                    // 关闭/跳过类：保留 click 步，不生成 hide（P1-1）
                    lastClick = null;
                    lastClickStep = null;
                }
                continue;
            }
            if ("click".equals(e.kind)) {
                if (isAdPattern(e)) {
                    // P1-1：关闭/跳过按钮生成动态 click 点掉广告，
                    // 广告本体才生成 hide；藏关闭按钮本身关不掉广告。
                    Step st = isCloseSkipPattern(e)
                            ? adCloseClickStep(e) : hideStep(e);
                    String key = st.action + "|" + selectorKey(st.selector);
                    if (dynamicKeys.add(key)) rs.steps.add(st);
                    lastClick = null;
                    lastClickStep = null;
                    continue;
                }
                Step st = new Step();
                st.action = "click";
                st.triggerActivity = nz(e.activity);
                st.selector = selectorOf(e);
                st.enabled = st.selector.score >= SCORE_MEDIUM;
                st.success = nextActivity(ev, i);
                if (st.success.isEmpty())
                    st.success = "控件点击后界面变化或下一步出现";
                else st.success = "跳转到 " + st.success;
                if (st.selector.uniqueUnknown)
                    st.success += "（唯一性未确认：录制扫描截断）";
                st.hookHint = hookHint(e);
                rs.steps.add(st);
                lastClick = e;
                lastClickStep = st;
                continue;
            }
            if ("touch".equals(e.kind)) {
                Step st = new Step();
                st.action = "click";
                st.triggerActivity = nz(e.activity);
                st.selector = selectorOf(e);
                st.enabled = false; // 无控件信号，低置信须确认
                st.success = "坐标点击后界面变化（低置信，须确认）";
                st.hookHint = hookHint(e);
                rs.steps.add(st);
                continue;
            }
            // activity/visibility 只作成功判据上下文，不单独成步
        }
        for (int i = 0; i < rs.steps.size(); i++) rs.steps.get(i).idx = i;
        return rs;
    }

    private static Step hideStep(Event e) {
        Step st = new Step();
        st.action = "hide";
        st.dynamic = true;
        st.triggerActivity = ""; // 动态出现，任意界面持续扫描
        st.selector = selectorOf(e);
        st.enabled = st.selector.score >= SCORE_MEDIUM;
        st.success = "目标控件不可见（GONE）"
                + (st.selector.uniqueUnknown
                        ? "（唯一性未确认：录制扫描截断）" : "");
        st.hookHint = hookHint(e);
        return st;
    }

    /** 广告关闭/跳过动态 click 步（P1-1）：任意界面扫描、重复出现
     *  重复点，不进 click 链指针（开屏/弹窗每次出现都要点）。 */
    private static Step adCloseClickStep(Event e) {
        Step st = new Step();
        st.action = "click";
        st.dynamic = true;
        st.triggerActivity = ""; // 广告动态出现，任意界面持续扫描
        st.selector = selectorOf(e);
        st.enabled = st.selector.score >= SCORE_MEDIUM;
        st.success = "自动点击关闭/跳过按钮后广告消失或界面变化"
                + (st.selector.uniqueUnknown
                        ? "（唯一性未确认：录制扫描截断）" : "");
        st.hookHint = hookHint(e);
        return st;
    }

    /** 二级 Hook 模板建议：只建议不自动生成 method_hook。 */
    static String hookHint(Event e) {
        String act = nz(e.activity);
        if (act.isEmpty()) return "";
        return "Hook模板建议: method_hook cls=" + act
                + " method=onResume（或链路必经方法）+ field_set/arg_rewrite，"
                + "须 AI 用 dex_search 定位字段/参数后手动建，不自动生成";
    }

    private static String nextActivity(List<Event> ev, int i) {
        for (int j = i + 1; j < ev.size(); j++) {
            Event n = ev.get(j);
            if ("activity".equals(n.kind) && !nz(n.activity).isEmpty()
                    && !n.activity.equals(ev.get(i).activity))
                return n.activity;
            if ("click".equals(n.kind) || "mark".equals(n.kind)) break;
        }
        return "";
    }

    static String selectorKey(Selector s) {
        return s.idName + "|" + s.text + "|" + s.desc + "|" + s.cls;
    }

    static Event copy(Event e) {
        Event c = new Event();
        c.kind = e.kind; c.activity = e.activity; c.idName = e.idName;
        c.text = e.text; c.desc = e.desc; c.cls = e.cls; c.path = e.path;
        c.container = e.container; c.x = e.x; c.y = e.y;
        c.sameNameCount = e.sameNameCount;
        c.sameNameUnknown = e.sameNameUnknown; c.password = e.password;
        c.flutter = e.flutter; c.t = e.t;
        return c;
    }

    // ---------- 执行判定（防误触） ----------
    public enum Verdict { EXECUTE, SHADOW_ONLY, STOP_NONE, STOP_MULTI,
                          STOP_LOW, STOP_DISABLED, STOP_FINGERPRINT,
                          STOP_TRUNCATED }

    /**
     * 一步执行判定：命中多/零停、低置信停、禁用停、指纹不一致降
     * shadow、shadow 只描边。宁可停下不乱点。
     */
    public static Verdict verdict(Step st, int hitCount, boolean shadow,
                                  long ruleVc, long currentVc) {
        return verdict(st, hitCount, shadow, ruleVc, currentVc, false);
    }

    /**
     * 带扫描截断标记的判定（P1-5）：控件树扫描封顶（节点数/深度）
     * 时命中 1 个也不能断定唯一（封顶外可能还有同名控件），正式
     * 执行停步 STOP_TRUNCATED 明示不确定；影子只描边安全，仍
     * SHADOW_ONLY 但调用方须在日志明示截断。
     */
    public static Verdict verdict(Step st, int hitCount, boolean shadow,
                                  long ruleVc, long currentVc,
                                  boolean scanTruncated) {
        if (st == null || !st.enabled) return Verdict.STOP_DISABLED;
        if (hitCount <= 0) return Verdict.STOP_NONE;
        if (hitCount > 1) return Verdict.STOP_MULTI;
        if (st.selector.score < SCORE_MEDIUM) return Verdict.STOP_LOW;
        if (ruleVc > 0 && currentVc > 0 && ruleVc != currentVc)
            return Verdict.STOP_FINGERPRINT;
        if (shadow) return Verdict.SHADOW_ONLY;
        if (scanTruncated) return Verdict.STOP_TRUNCATED;
        return Verdict.EXECUTE;
    }

    /**
     * click 链指针键（P1-2）：影子与正式分开计数，影子试跑推进
     * 不污染正式执行指针；规则规格变化（改 shadow/编辑规则）换键
     * 自动从头，不拿旧指针套新步骤。
     */
    public static String ptrKey(String pluginId, boolean shadow,
                                String ruleSpec) {
        return nz(pluginId) + "|" + (shadow ? "shadow" : "exec")
                + "|" + crc32Hex(nz(ruleSpec));
    }

    /** click 链是否已走完。ptr 是链内序号（第几个非动态 click 步），
     *  不是步 idx：动态步（hide/广告关闭）插在链中间时 idx 不连续，
     *  按 idx 比会让链永远卡在动态步之后。影子走完后调用方重置
     *  指针，下一轮试跑从头（P1-2）；正式执行不重置，防链尾画面
     *  仍含首步选择器时自动循环重跑。 */
    public static boolean clickChainDone(List<Step> steps, int ptr) {
        if (steps == null) return true;
        int chain = 0;
        for (Step st : steps) {
            if (st != null && "click".equals(st.action) && !st.dynamic)
                chain++;
        }
        return ptr >= chain;
    }

    /** 健康度：近 N 次命中恰 1 的比例 0-100（无数据=-1）。 */
    public static int health(List<Integer> hitCounts) {
        if (hitCounts == null || hitCounts.isEmpty()) return -1;
        int ok = 0;
        for (Integer h : hitCounts) if (h != null && h.intValue() == 1) ok++;
        return ok * 100 / hitCounts.size();
    }

    /** 选择器匹配（纯逻辑口径，注入层同口径）：id/text/desc 全等才算。 */
    public static boolean matches(Selector s, String idName, String text,
                                  String desc, String cls) {
        if (s == null) return false;
        boolean any = false;
        if (!s.idName.isEmpty()) {
            any = true;
            if (!s.idName.equals(nz(idName))) return false;
        }
        if (!s.text.isEmpty()) {
            any = true;
            if (!s.text.equals(cap(nz(text), TEXT_CAP))) return false;
        }
        if (!s.desc.isEmpty()) {
            any = true;
            if (!s.desc.equals(cap(nz(desc), TEXT_CAP))) return false;
        }
        if (!any) {
            // 只有类名/位置：不算可靠匹配（低置信步本就禁用）
            return false;
        }
        return true;
    }

    // ---------- 编码/解码 ----------
    /** 规则集编码为 ruleSpec 文本（多行，字段 tab 分隔并转义）。 */
    public static String encodeRules(RuleSet rs) {
        StringBuilder sb = new StringBuilder();
        sb.append("#rule v1 pkg=").append(esc(rs.pkg))
          .append(" vc=").append(rs.versionCode)
          .append(" shadow=").append(rs.shadow ? "1" : "0").append('\n');
        for (Step st : rs.steps) {
            Selector s = st.selector;
            sb.append("step\t").append(st.idx).append('\t')
              .append(esc(st.action)).append('\t')
              .append(esc(st.triggerActivity)).append('\t')
              .append(esc(encodeSelector(s))).append('\t')
              .append(s.score).append('\t')
              .append(st.enabled ? "1" : "0").append('\t')
              .append(st.timeoutMs).append('\t')
              .append(esc(st.success)).append('\t')
              .append(esc(st.hookHint)).append('\t')
              .append(st.dynamic ? "1" : "0").append('\n');
        }
        return sb.toString();
    }

    public static RuleSet decodeRules(String text) {
        RuleSet rs = new RuleSet();
        if (text == null) return rs;
        for (String line : text.split("\n")) {
            if (line.trim().isEmpty()) continue;
            if (line.startsWith("#rule")) {
                for (String tok : line.split(" ")) {
                    if (tok.startsWith("pkg=")) rs.pkg = unesc(tok.substring(4));
                    else if (tok.startsWith("vc=")) {
                        try { rs.versionCode = Long.parseLong(tok.substring(3)); }
                        catch (Exception e) { rs.versionCode = -1; }
                    } else if (tok.startsWith("shadow="))
                        rs.shadow = !"0".equals(tok.substring(7));
                }
                continue;
            }
            List<String> f = PluginConfig.splitEscaped(line);
            if (f.size() < 9 || !"step".equals(f.get(0))) continue;
            Step st = new Step();
            try { st.idx = Integer.parseInt(f.get(1).trim()); }
            catch (Exception e) { st.idx = rs.steps.size(); }
            st.action = f.get(2).trim();
            if (!"hide".equals(st.action) && !"click".equals(st.action)
                    && !"wait".equals(st.action)) st.action = "click";
            st.triggerActivity = f.get(3);
            st.selector = decodeSelector(f.get(4));
            try { st.selector.score = Integer.parseInt(f.get(5).trim()); }
            catch (Exception e) { st.selector.score = 0; }
            st.enabled = "1".equals(f.get(6).trim());
            try { st.timeoutMs = Long.parseLong(f.get(7).trim()); }
            catch (Exception e) { st.timeoutMs = DEFAULT_TIMEOUT_MS; }
            st.success = f.get(8);
            if (f.size() > 9) st.hookHint = f.get(9);
            // 旧规格无 dynamic 列：默认 false（hide 仍按动作动态扫描）
            if (f.size() > 10) st.dynamic = "1".equals(f.get(10).trim());
            rs.steps.add(st);
        }
        return rs;
    }

    static String encodeSelector(Selector s) {
        return "id=" + pct(s.idName) + ";text=" + pct(s.text)
                + ";desc=" + pct(s.desc) + ";cls=" + pct(s.cls)
                + ";path=" + pct(s.path) + ";list=" + pct(s.container)
                + ";x=" + s.x + ";y=" + s.y
                + (s.uniqueUnknown ? ";unk=1" : "");
    }

    static Selector decodeSelector(String enc) {
        Selector s = new Selector();
        if (enc == null) return s;
        for (String kv : enc.split(";", -1)) {
            int eq = kv.indexOf('=');
            if (eq <= 0) continue;
            String k = kv.substring(0, eq), v = unpct(kv.substring(eq + 1));
            if ("id".equals(k)) s.idName = v;
            else if ("text".equals(k)) s.text = v;
            else if ("desc".equals(k)) s.desc = v;
            else if ("cls".equals(k)) s.cls = v;
            else if ("path".equals(k)) s.path = v;
            else if ("list".equals(k)) s.container = v;
            else if ("x".equals(k)) { try { s.x = Integer.parseInt(v); } catch (Exception e) {} }
            else if ("y".equals(k)) { try { s.y = Integer.parseInt(v); } catch (Exception e) {} }
            else if ("unk".equals(k)) s.uniqueUnknown = "1".equals(v);
        }
        return s;
    }

    /** 事件序列编码（导出）：首行 #rec，每事件一行 tab 字段。 */
    public static String encodeEvents(String pkg, long vc,
                                      List<Event> events) {
        StringBuilder sb = new StringBuilder();
        int n = events == null ? 0 : Math.min(events.size(), MAX_EVENTS);
        sb.append("#rec v1 pkg=").append(esc(nz(pkg)))
          .append(" vc=").append(vc).append(" n=").append(n).append('\n');
        if (events != null) {
            int c = 0;
            for (Event e0 : events) {
                if (c++ >= MAX_EVENTS) break;
                Event e = sanitize(copy(e0));
                sb.append(esc(e.kind)).append('\t').append(esc(e.activity))
                  .append('\t').append(esc(e.idName)).append('\t')
                  .append(esc(e.text)).append('\t').append(esc(e.desc))
                  .append('\t').append(esc(e.cls)).append('\t')
                  .append(esc(e.path)).append('\t').append(esc(e.container))
                  .append('\t').append(e.x).append('\t').append(e.y)
                  .append('\t').append(Math.max(1, e.sameNameCount))
                  .append('\t').append(e.password ? "1" : "0")
                  .append('\t').append(e.flutter ? "1" : "0")
                  .append('\t').append(e.t)
                  .append('\t').append(e.sameNameUnknown ? "1" : "0")
                  .append('\n');
            }
        }
        return sb.toString();
    }

    public static final class Recording {
        public String pkg = "";
        public long versionCode = -1;
        public List<Event> events = new ArrayList<Event>();
    }

    public static Recording decodeEvents(String text) {
        Recording r = new Recording();
        if (text == null) return r;
        for (String line : text.split("\n")) {
            if (line.trim().isEmpty()) continue;
            if (line.startsWith("#rec")) {
                for (String tok : line.split(" ")) {
                    if (tok.startsWith("pkg=")) r.pkg = unesc(tok.substring(4));
                    else if (tok.startsWith("vc=")) {
                        try { r.versionCode = Long.parseLong(tok.substring(3)); }
                        catch (Exception e) { r.versionCode = -1; }
                    }
                }
                continue;
            }
            List<String> f = PluginConfig.splitEscaped(line);
            if (f.size() < 14) continue;
            Event e = new Event();
            e.kind = f.get(0).trim(); e.activity = f.get(1);
            e.idName = f.get(2); e.text = f.get(3); e.desc = f.get(4);
            e.cls = f.get(5); e.path = f.get(6); e.container = f.get(7);
            e.x = parseInt(f.get(8), -1); e.y = parseInt(f.get(9), -1);
            e.sameNameCount = Math.max(1, parseInt(f.get(10), 1));
            e.password = "1".equals(f.get(11).trim());
            e.flutter = "1".equals(f.get(12).trim());
            try { e.t = Long.parseLong(f.get(13).trim()); }
            catch (Exception ex) { e.t = 0; }
            // 旧导出无第 15 列：唯一性未知默认 false
            if (f.size() > 14)
                e.sameNameUnknown = "1".equals(f.get(14).trim());
            r.events.add(sanitize(e)); // 导入端双查脱敏
            if (r.events.size() >= MAX_EVENTS) break;
        }
        return r;
    }

    /** CRC32 校验和 hex（导出分片完整性）。 */
    public static String crc32Hex(String text) {
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        try { crc.update((text == null ? "" : text).getBytes("UTF-8")); }
        catch (Exception e) { /* UTF-8 必有 */ }
        return String.format("%08x", crc.getValue());
    }

    /** 规则摘要（列表/AI 回显）：步数/动作分布/低置信数/shadow。 */
    public static String summarize(RuleSet rs) {
        int hide = 0, click = 0, low = 0, disabled = 0;
        for (Step st : rs.steps) {
            if ("hide".equals(st.action)) hide++; else click++;
            if (st.selector.score < SCORE_MEDIUM) low++;
            if (!st.enabled) disabled++;
        }
        return "共 " + rs.steps.size() + " 步（隐藏 " + hide + " / 点击 "
                + click + "），低置信 " + low + " 步，禁用 " + disabled
                + " 步，" + (rs.shadow ? "影子试跑（只描边不执行）" : "正式执行")
                + "，指纹 vc=" + rs.versionCode;
    }

    static int parseInt(String s, int dft) {
        try { return Integer.parseInt(s.trim()); }
        catch (Exception e) { return dft; }
    }
    static String nz(String s) { return s == null ? "" : s; }
    static String esc(String s) { return PluginConfig.esc(nz(s)); }
    static String unesc(String s) {
        List<String> f = PluginConfig.splitEscaped(nz(s));
        return f.isEmpty() ? "" : f.get(0);
    }
    /** 值转义：% ; = tab 换行，避免选择器分隔符冲突。 */
    static String pct(String s) {
        return nz(s).replace("%", "%25").replace(";", "%3B")
                .replace("=", "%3D").replace("\t", "%09")
                .replace("\n", "%0A").replace("\r", "%0D").replace(" ", "%20");
    }
    static String unpct(String s) {
        return nz(s).replace("%20", " ").replace("%0D", "\r")
                .replace("%0A", "\n").replace("%09", "\t")
                .replace("%3D", "=").replace("%3B", ";")
                .replace("%25", "%");
    }
}
