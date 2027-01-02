package com.lvmancang.apkaistudio;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * v9.1.3 补充任务：目标 APK 安装后启动闪退诊断与修复闭环（纯逻辑，桌面可测）。
 *
 * <p>状态细分：APK_BUILT / SIGNATURE_VERIFIED / INSTALLED / LAUNCH_PASSED /
 * RUNTIME_STABLE / SMOKE_TEST_PASSED，以及 FAILED / BLOCKED / NOT_TESTED。
 * 安装成功 != 启动成功 != 功能正常；启动闪退必须 FAILED，不得 partial 当成功；
 * 设备/环境不可用 BLOCKED/NOT_TESTED，不得误报目标 APK 崩溃。</p>
 *
 * <p>S5 拆 S5.1 完整性 / S5.2 签名 / S5.3 安装 / S5.4 启动 / S5.5 崩溃监控 /
 * S5.6 冒烟 / S5.7 归档，错误码区分安装失败/签名冲突/设备不可用/启动闪退。
 * 本类不依赖 Android API：真机采集在 BridgeInstall，分类/根因/账本/回滚判定在此。</p>
 */
public final class RuntimeVerify {
    private RuntimeVerify() {}

    public static final String APK_BUILT = "APK_BUILT";
    public static final String SIGNATURE_VERIFIED = "SIGNATURE_VERIFIED";
    public static final String INSTALLED = "INSTALLED";
    public static final String LAUNCH_PASSED = "LAUNCH_PASSED";
    public static final String RUNTIME_STABLE = "RUNTIME_STABLE";
    public static final String SMOKE_TEST_PASSED = "SMOKE_TEST_PASSED";
    public static final String FAILED = "FAILED";
    public static final String BLOCKED = "BLOCKED";
    public static final String NOT_TESTED = "NOT_TESTED";

    public static final String PASS = "PASS";
    public static final String FAIL = "FAIL";
    // BLOCKED / NOT_TESTED 同上复用

    public static final String ERR_NONE = "NONE";
    public static final String ERR_APK_INVALID = "APK_INVALID";
    public static final String ERR_SIGNATURE_INVALID = "SIGNATURE_INVALID";
    public static final String ERR_SIGNATURE_CONFLICT = "SIGNATURE_CONFLICT";
    public static final String ERR_INSTALL_FAILED = "INSTALL_FAILED";
    public static final String ERR_DEVICE_UNAVAILABLE = "DEVICE_UNAVAILABLE";
    public static final String ERR_LAUNCH_CRASH = "LAUNCH_CRASH";
    public static final String ERR_LAUNCH_UNCONFIRMED = "LAUNCH_UNCONFIRMED";
    public static final String ERR_LAUNCH_NO_ENTRY = "LAUNCH_NO_ENTRY";
    public static final String ERR_RUNTIME_CRASH = "RUNTIME_CRASH";
    public static final String ERR_SMOKE_FAILED = "SMOKE_FAILED";
    public static final String ERR_EVIDENCE_MISSING = "EVIDENCE_MISSING";

    public static final String[] S5_STEPS = {
        "S5.1 APK产物完整性", "S5.2 签名验证", "S5.3 安装验证",
        "S5.4 启动验证", "S5.5 崩溃监控", "S5.6 功能冒烟测试", "S5.7 结果归档"
    };

    /** 一次 S5 流水线输入（模拟/真机采集后填入；null/空表示未测，不臆造）。 */
    public static final class Input {
        public boolean apkBuilt;            // S5.1 产物存在/可解析/哈希已记
        public Boolean signatureOk;         // S5.2 null=未测
        public boolean signatureConflict;   // 安装时签名冲突（单独错误码）
        public boolean deviceAvailable = true;
        public Boolean installOk;           // S5.3 null=未测/未执行
        public Boolean launchOk;            // S5.4 null=未测
        public Boolean crashFree;           // S5.5 观察窗口无崩溃 null=日志取不到/未测
        public boolean crashObserved;       // 观察到目标包崩溃段（闪退证据）
        public Boolean smokeOk;             // S5.6 null=未测
        public boolean smokeRequired;       // 任务定义了核心路径才要求冒烟
        public boolean smokeRequiredKnown;  // false=调用方未声明，不得臆造未定义
        public Boolean archived;            // S5.7 null=未测
    }

    public static final class Pipeline {
        public final String[] steps = new String[7]; // PASS/FAIL/BLOCKED/NOT_TESTED
        public String state = NOT_TESTED;  // 细分状态
        public String errorCode = ERR_NONE;
        public boolean doneAllowed;
        public String summary = "";

        public String toText() {
            StringBuilder sb = new StringBuilder();
            sb.append("S5运行验收 state=").append(state)
              .append(" errorCode=").append(errorCode)
              .append(" doneAllowed=").append(doneAllowed).append('\n');
            for (int i = 0; i < 7; i++)
                sb.append(S5_STEPS[i]).append(": ").append(steps[i]).append('\n');
            sb.append(summary);
            return sb.toString();
        }
    }

    /**
     * S5 判定。依赖未通过不得 DONE；闪退 FAILED；设备不可用 BLOCKED；
     * 冒烟未定义只能报启动通过、功能未测试（smokeRequired=false 时
     * LAUNCH/RUNTIME 可达，但 SMOKE_TEST_PASSED 不成立、done 须任务口径）。
     */
    public static Pipeline evaluate(Input in) {
        Pipeline p = new Pipeline();
        for (int i = 0; i < 7; i++) p.steps[i] = NOT_TESTED;
        if (in == null) { p.summary = "无输入，未测试"; return p; }
        // S5.1
        if (!in.apkBuilt) {
            p.steps[0] = FAIL; p.state = FAILED; p.errorCode = ERR_APK_INVALID;
            p.summary = "APK 产物完整性未通过，后续未执行";
            return finish(p, in);
        }
        p.steps[0] = PASS; p.state = APK_BUILT;
        // S5.2
        if (in.signatureOk == null) {
            p.steps[1] = NOT_TESTED;
            p.summary = "签名未验证，不得标记 DONE";
            return finish(p, in);
        }
        if (!in.signatureOk) {
            p.steps[1] = FAIL; p.state = FAILED;
            p.errorCode = in.signatureConflict
                    ? ERR_SIGNATURE_CONFLICT : ERR_SIGNATURE_INVALID;
            p.summary = "签名验证失败（与启动闪退分开报告）";
            return finish(p, in);
        }
        p.steps[1] = PASS; p.state = SIGNATURE_VERIFIED;
        // 设备不可用：安装/启动无法确认，BLOCKED 不误报崩溃
        if (!in.deviceAvailable) {
            p.steps[2] = BLOCKED; p.steps[3] = BLOCKED; p.steps[4] = BLOCKED;
            p.state = BLOCKED; p.errorCode = ERR_DEVICE_UNAVAILABLE;
            p.summary = "设备/测试环境不可用，安装与启动未确认（不是目标 APK 崩溃）";
            return finish(p, in);
        }
        // S5.3
        if (in.installOk == null) {
            p.summary = "安装未测试，不得标记 DONE";
            return finish(p, in);
        }
        if (!in.installOk) {
            p.steps[2] = FAIL; p.state = FAILED;
            p.errorCode = in.signatureConflict
                    ? ERR_SIGNATURE_CONFLICT : ERR_INSTALL_FAILED;
            p.summary = in.signatureConflict
                    ? "安装失败：签名冲突（单独报告，不归类启动闪退）"
                    : "安装失败（与启动闪退分开报告）";
            return finish(p, in);
        }
        p.steps[2] = PASS; p.state = INSTALLED;
        // S5.5 崩溃证据优先于启动结论：闪退必须 FAILED
        if (in.crashObserved) {
            p.steps[3] = FAIL; p.steps[4] = FAIL;
            p.state = FAILED; p.errorCode = ERR_LAUNCH_CRASH;
            p.summary = "安装成功但启动/运行观察到目标包崩溃（闪退），整体 FAILED，不得 partial/DONE";
            return finish(p, in);
        }
        // S5.4
        if (in.launchOk == null) {
            p.summary = "已安装，启动未测试；安装成功不等于启动成功";
            return finish(p, in);
        }
        if (!in.launchOk) {
            p.steps[3] = FAIL; p.state = FAILED;
            p.errorCode = ERR_LAUNCH_UNCONFIRMED;
            p.summary = "启动未确认存活（无崩溃证据时不臆造闪退根因）";
            return finish(p, in);
        }
        p.steps[3] = PASS; p.state = LAUNCH_PASSED;
        // S5.5
        if (in.crashFree == null) {
            p.steps[4] = NOT_TESTED;
            p.summary = "启动通过，崩溃监控日志取不到/未测，稳定运行未确认";
            return finish(p, in);
        }
        if (!in.crashFree) {
            p.steps[4] = FAIL; p.state = FAILED; p.errorCode = ERR_RUNTIME_CRASH;
            p.summary = "运行观察窗口内崩溃，整体 FAILED";
            return finish(p, in);
        }
        p.steps[4] = PASS; p.state = RUNTIME_STABLE;
        // S5.6
        if (in.smokeOk == null) {
            p.steps[5] = NOT_TESTED;
            p.summary = !in.smokeRequiredKnown
                    ? "启动/稳定通过，调用方未声明是否要求功能冒烟，冒烟未测试，不得标记 DONE"
                    : in.smokeRequired
                    ? "启动/稳定通过，核心功能冒烟未测试，不得标记 DONE"
                    : "启动验证通过，功能未测试（调用方声明未定义核心路径）";
            return finish(p, in);
        }
        if (!in.smokeOk) {
            p.steps[5] = FAIL; p.state = FAILED; p.errorCode = ERR_SMOKE_FAILED;
            p.summary = "功能冒烟失败，启动成功不等于功能正常";
            return finish(p, in);
        }
        p.steps[5] = PASS; p.state = SMOKE_TEST_PASSED;
        p.summary = "S5.1-S5.6 通过";
        return finish(p, in);
    }

    private static Pipeline finish(Pipeline p, Input in) {
        // S5.7 归档：已归档 PASS；未测 NOT_TESTED（不掩盖前面的 FAIL/BLOCKED）
        if (in.archived != null) p.steps[6] = in.archived ? PASS : FAIL;
        // DONE 门槛：无 FAIL/BLOCKED，且达到任务要求的最高状态
        boolean anyFail = false, anyBlocked = false;
        for (String s : p.steps) {
            if (FAIL.equals(s)) anyFail = true;
            if (BLOCKED.equals(s)) anyBlocked = true;
        }
        if (anyFail || anyBlocked) { p.doneAllowed = false; return p; }
        if (!in.smokeRequiredKnown) {
            p.doneAllowed = false;
        } else if (in.smokeRequired) {
            p.doneAllowed = SMOKE_TEST_PASSED.equals(p.state)
                    && PASS.equals(p.steps[6]);
        } else {
            // 未定义冒烟：只允许以 LAUNCH/RUNTIME 口径收尾，
            // 调用方不得宣称功能正常；归档未做同样不 DONE
            p.doneAllowed = (RUNTIME_STABLE.equals(p.state)
                    || SMOKE_TEST_PASSED.equals(p.state))
                    && PASS.equals(p.steps[6]);
        }
        return p;
    }

    // ---------- 阶段 B/C：崩溃分类与根因 ----------

    public static final class Crash {
        public boolean found;
        public String category = "UNKNOWN"; // 见 classify 类别表
        public String directException = ""; // 直接异常（表象）
        public String deepestCause = "";    // 最深 Caused by（根因候选，非确认）
        public String process = "";
        public String pid = "";
        public String firstAppFrame = "";
        public final List<String> frames = new ArrayList<String>();
        public final List<String> causeChain = new ArrayList<String>();
        public String rawHash = "";
        public boolean evidenceMissing;     // 首次日志缺失
    }

    private static final String[][] CATEGORIES = {
        {"VerifyError", "VERIFY_ERROR"},
        {"NoSuchMethodError", "NO_SUCH_METHOD"},
        {"NoClassDefFoundError", "NO_CLASS_DEF_FOUND"},
        {"ClassNotFoundException", "CLASS_NOT_FOUND"},
        {"Resources.NotFoundException", "RESOURCE_NOT_FOUND"},
        {"NotFoundException", "RESOURCE_NOT_FOUND"},
        {"SecurityException", "SECURITY"},
        {"UnsatisfiedLinkError", "UNSATISFIED_LINK"},
        {"RuntimeException", "RUNTIME_EXCEPTION"},
    };

    private static final Pattern P_PROCESS =
            Pattern.compile("Process:\\s*([^,\\s]+)(?:,\\s*PID:\\s*(\\d+))?");
    private static final Pattern P_CAUSED =
            Pattern.compile("Caused by:\\s*([\\w.$]+)(?::\\s*(.*))?");
    private static final Pattern P_FRAME =
            Pattern.compile("^\\s*at\\s+([\\w.$]+)\\.([\\w$<>]+)\\(([^)]*)\\)");
    private static final Pattern P_EXC =
            Pattern.compile("^\\s*(?:[\\w.$]+:\\s*)?([\\w.$]+(?:Exception|Error|Throwable))(?::\\s*(.*))?$");

    /**
     * 分类原始 logcat/崩溃段。只引导诊断，不凭异常名自动套补丁。
     * log 为空/null => evidenceMissing=true、found=false，不臆造。
     * 正常日志（无 FATAL/Fatal signal/ANR）found=false，不误判。
     */
    public static Crash classify(String log, String pkg) {
        Crash c = new Crash();
        if (log == null || log.trim().isEmpty()) {
            c.evidenceMissing = true;
            return c;
        }
        c.rawHash = sha256(log.getBytes(StandardCharsets.UTF_8));
        boolean fatal = log.contains("FATAL EXCEPTION");
        boolean nativeCrash = log.contains("Fatal signal")
                || Pattern.compile("signal\\s+\\d+\\s*\\(SIG(SEGV|ABRT|BUS|ILL)\\)")
                        .matcher(log).find();
        boolean anr = Pattern.compile("(?i)\\bANR in\\s+\\S+").matcher(log).find();
        if (!fatal && !nativeCrash && !anr) return c;
        c.found = true;
        String[] rawLines = log.split("\n");
        String[] lines = new String[rawLines.length];
        for (int i = 0; i < rawLines.length; i++)
            lines[i] = stripLogcatPrefix(rawLines[i]);
        for (String line : lines) {
            Matcher pm = P_PROCESS.matcher(line);
            if (pm.find() && c.process.isEmpty()) {
                c.process = pm.group(1);
                if (pm.group(2) != null) c.pid = pm.group(2);
            }
            Matcher cm = P_CAUSED.matcher(line);
            if (cm.find()) c.causeChain.add(cm.group(1));
            Matcher fm = P_FRAME.matcher(line);
            if (fm.find()) {
                String frame = fm.group(1) + "." + fm.group(2)
                        + "(" + fm.group(3) + ")";
                if (c.frames.size() < 40) c.frames.add(frame);
                if (c.firstAppFrame.isEmpty() && pkg != null
                        && !pkg.isEmpty() && fm.group(1).startsWith(pkg + "."))
                    c.firstAppFrame = frame;
            }
            if (c.directException.isEmpty() && fatal) {
                // FATAL 段内第一条异常类行（跳过 FATAL EXCEPTION: main 本身）
                String t = line.trim();
                if (!t.startsWith("FATAL EXCEPTION")
                        && !t.startsWith("Process:")
                        && !t.startsWith("Caused by:")
                        && !t.startsWith("at ")) {
                    Matcher em = P_EXC.matcher(t);
                    if (em.matches()) c.directException = em.group(1);
                }
            }
        }
        if (!c.causeChain.isEmpty())
            c.deepestCause = c.causeChain.get(c.causeChain.size() - 1);
        else
            c.deepestCause = c.directException;
        String basis = !c.deepestCause.isEmpty() ? c.deepestCause
                : c.directException;
        if (anr && !fatal && !nativeCrash) c.category = "ANR";
        else if (nativeCrash && !fatal) c.category = "FATAL_SIGNAL";
        else {
            c.category = "UNKNOWN";
            for (String[] kv : CATEGORIES) {
                if (basis.endsWith(kv[0]) || basis.contains(kv[0])) {
                    c.category = kv[1]; break;
                }
            }
            if ("UNKNOWN".equals(c.category) && nativeCrash)
                c.category = "FATAL_SIGNAL";
            if ("UNKNOWN".equals(c.category) && anr) c.category = "ANR";
        }
        // 包名核对：Process/ANR 明确是别的应用时不冒充目标崩溃；
        // 无 Process 行时保留（生产 crashSegment 已按包过滤），但不回退
        // frames[0] 冒充首个应用帧。
        if (pkg != null && !pkg.isEmpty() && !c.process.isEmpty()
                && !pkg.equals(c.process)
                && !c.process.startsWith(pkg + ":")) {
            c.found = false; c.category = "UNKNOWN";
            c.firstAppFrame = "";
        }
        return c;
    }

    /** 去 logcat 前缀：epoch / threadtime / brief，无前缀原文返回。 */
    static String stripLogcatPrefix(String line) {
        if (line == null) return "";
        String s = line.trim();
        // epoch: 1700000000.000  pid tid E Tag: msg
        Matcher m = Pattern.compile(
            "^\\d+\\.\\d+\\s+\\d+\\s+\\d+\\s+[VDIWEF]\\s+[^:]+:\\s*(.*)$")
            .matcher(s);
        if (m.matches()) return m.group(1);
        // threadtime: MM-DD HH:MM:SS.mmm pid tid E Tag: msg
        m = Pattern.compile(
            "^\\d{2}-\\d{2}\\s+\\d{2}:\\d{2}:\\d{2}\\.\\d+\\s+\\d+\\s+\\d+\\s+[VDIWEF]\\s+[^:]+:\\s*(.*)$")
            .matcher(s);
        if (m.matches()) return m.group(1);
        // brief: E/Tag( pid): msg
        m = Pattern.compile("^[VDIWEF]/[^\\(]+\\(\\s*\\d+\\):\\s*(.*)$")
            .matcher(s);
        if (m.matches()) return m.group(1);
        return s;
    }

    public static final class RootCause {
        public String directException = "";
        public String deepestCandidate = "";
        public String category = "UNKNOWN";
        public String mappedSmali = "";     // 首个应用帧映射的 Smali 候选路径
        public boolean mappedToChanged;     // 映射文件在本轮修改清单内
        public final List<String> evidence = new ArrayList<String>();
        public final List<String> counter = new ArrayList<String>();
        public String confidence = "LOW";   // LOW/MEDIUM/HIGH
        public String suggestedExperiment = "";
        public boolean evidenceMissing;

        public String toText() {
            StringBuilder sb = new StringBuilder();
            sb.append("直接异常: ").append(directException.isEmpty()
                    ? "（无证据）" : directException).append('\n');
            sb.append("最深根因候选: ").append(deepestCandidate.isEmpty()
                    ? "（无证据，不臆造）" : deepestCandidate)
              .append(" [").append(category).append("]\n");
            sb.append("置信度: ").append(confidence)
              .append(evidenceMissing ? "（首次日志缺失，已降置信度）" : "")
              .append('\n');
            sb.append("支持证据:\n");
            for (String e : evidence) sb.append("- ").append(e).append('\n');
            sb.append("反证/不确定:\n");
            for (String e : counter) sb.append("- ").append(e).append('\n');
            sb.append("建议验证实验: ").append(suggestedExperiment);
            return sb.toString();
        }
    }

    /** 帧类名 -> Smali 候选相对路径（com.x.Main -> smali/com/x/Main.smali）。 */
    public static String smaliPathForFrame(String frame) {
        if (frame == null || frame.isEmpty()) return "";
        int paren = frame.indexOf('(');
        String head = paren > 0 ? frame.substring(0, paren) : frame;
        int lastDot = head.lastIndexOf('.');
        if (lastDot <= 0) return "";
        String cls = head.substring(0, lastDot);
        int inner = cls.indexOf('$');
        if (inner > 0) cls = cls.substring(0, inner);
        return "smali/" + cls.replace('.', '/') + ".smali";
    }

    /**
     * 根因分析：直接异常与最深候选分开；映射修改文件；基线对照；
     * 首次日志缺失标证据缺失降置信度。baselineCrash=null 表示基线未测，
     * baselineCrash.found=false 表示原始 APK 同条件未崩。
     */
    public static RootCause analyze(Crash crash, List<String> changedFiles,
                                    Crash baselineCrash,
                                    boolean firstLogMissing) {
        RootCause r = new RootCause();
        if (crash == null || crash.evidenceMissing || !crash.found) {
            r.evidenceMissing = true;
            r.confidence = "LOW";
            r.counter.add("首次崩溃日志缺失/无崩溃段，证据缺失，不得臆造根因，"
                    + "不得用后续版本日志冒充首次故障证据");
            r.suggestedExperiment = "用原始 APK 与当前失败 APK 在同一设备、"
                    + "相同安装条件和启动方式复现，先补齐启动前 logcat 边界与原始日志归档";
            return r;
        }
        r.directException = crash.directException;
        r.deepestCandidate = crash.deepestCause;
        r.category = crash.category;
        r.evidenceMissing = firstLogMissing;
        r.mappedSmali = smaliPathForFrame(crash.firstAppFrame);
        if (!crash.firstAppFrame.isEmpty())
            r.evidence.add("首个应用栈帧 " + crash.firstAppFrame
                    + (r.mappedSmali.isEmpty() ? ""
                        : "，映射 Smali 候选 " + r.mappedSmali));
        if (changedFiles != null && !r.mappedSmali.isEmpty()) {
            for (String f : changedFiles) {
                if (f != null && !f.trim().isEmpty()
                        && (f.endsWith(r.mappedSmali)
                        || r.mappedSmali.endsWith(f.replace('\\', '/')))) {
                    r.mappedToChanged = true;
                    r.evidence.add("映射文件在本轮修改清单内: " + f);
                    break;
                }
            }
            if (!r.mappedToChanged)
                r.counter.add("首个应用帧映射文件不在本轮修改清单内，"
                        + "修改与崩溃的直接关联未证实");
        } else {
            r.counter.add("无修改文件清单或栈帧无法映射，关联未证实");
        }
        if (baselineCrash == null) {
            r.counter.add("原始 APK 基线对照未做（同设备/同条件），"
                    + "不能确认崩溃由修改引入");
        } else if (baselineCrash.evidenceMissing) {
            r.counter.add("原始 APK 基线日志为空/缺失（证据缺失），"
                    + "不能当作基线未崩，基线对照未成立");
        } else if (!baselineCrash.found) {
            r.evidence.add("原始 APK 基线同条件未崩，修改版崩溃，"
                    + "支持修改引入（仍须最小补丁验证）");
        } else if (baselineCrash.category.equals(crash.category)
                && baselineCrash.deepestCause.equals(crash.deepestCause)) {
            r.counter.add("原始 APK 基线同条件出现相同崩溃，"
                    + "崩溃可能与修改无关，先查环境/原包问题");
        } else {
            r.evidence.add("基线崩溃与修改版不同（基线 "
                    + baselineCrash.category + "/" + baselineCrash.deepestCause
                    + "），异常已变化须重新诊断");
        }
        if (firstLogMissing)
            r.counter.add("首次崩溃日志缺失（系统缺陷），当前日志只能证明"
                    + "当前版本行为，不能冒充首次故障证据");
        int score = 0;
        if (!crash.deepestCause.isEmpty()) score++;
        if (r.mappedToChanged) score++;
        if (baselineCrash != null && !baselineCrash.evidenceMissing
                && !baselineCrash.found) score++;
        if (firstLogMissing) score--;
        r.confidence = score >= 3 ? "HIGH" : score >= 2 ? "MEDIUM" : "LOW";
        r.suggestedExperiment = "围绕单一假设做最小补丁，修复前快照，"
                + "重跑完整 S5.1-S5.7；分类仅引导诊断，不凭异常名自动套补丁";
        return r;
    }

    // ---------- 阶段 D：修复账本 / 停止 / 回滚 / 检查点 ----------

    public static final class Attempt {
        public String roundId = "";
        public String baselineHash = "";
        public String candidateHash = "";
        public String hypothesisId = "";
        public String rootCauseKey = "";   // 同根因判定键（类别+最深异常+首帧）
        public String logHash = "";
        public final List<String> changedFiles = new ArrayList<String>();
        public String patchDiff = "";
        public String buildResult = "";    // PASS/FAIL/NOT_TESTED
        public String installResult = "";
        public String launchResult = "";
        public String snapshotId = "";
        public boolean timedOut;

        public boolean failed() {
            return FAIL.equals(buildResult) || FAIL.equals(installResult)
                    || FAIL.equals(launchResult);
        }
        public String toLine() {
            return String.join("\t", esc(roundId), esc(baselineHash),
                    esc(candidateHash), esc(hypothesisId), esc(rootCauseKey),
                    esc(logHash), esc(String.join(",", changedFiles)),
                    esc(patchDiff), esc(buildResult), esc(installResult),
                    esc(launchResult), esc(snapshotId),
                    timedOut ? "TIMEOUT" : "");
        }
    }

    private static String esc(String s) {
        return s == null ? "" : s.replace("\t", " ").replace("\n", " ");
    }

    public static String rootCauseKey(Crash c) {
        if (c == null || !c.found) return "UNKNOWN";
        String frame = c.firstAppFrame == null ? "" : c.firstAppFrame;
        int paren = frame.indexOf('(');
        if (paren > 0) frame = frame.substring(0, paren); // 行号移位不换根因
        return c.category + "|" + c.deepestCause + "|" + frame;
    }

    public static final class Ledger {
        public final List<Attempt> attempts = new ArrayList<Attempt>();

        public void add(Attempt a) { if (a != null) attempts.add(a); }

        /** 末尾连续同根因失败次数：已证实成功或换根因失败即断；
         *  NOT_TESTED/未确认 attempt 不计数也不断连败（防插入绕过）。 */
        public int consecutiveSameCauseFailures(String key) {
            int n = 0;
            for (int i = attempts.size() - 1; i >= 0; i--) {
                Attempt a = attempts.get(i);
                if (a.failed()) {
                    if (key != null && key.equals(a.rootCauseKey)) n++;
                    else break;
                } else if (PASS.equals(a.launchResult)
                        || PASS.equals(a.installResult)) break;
                // 其余未确认：跳过
            }
            return n;
        }

        /**
         * 下一步决策：CONTINUE / STOP_DEEP_DIAGNOSIS（同根因连败>=3）/
         * REDIAGNOSE（异常或首帧变化）/ ROLLBACK（修复引入新崩溃）/
         * CHECKPOINT（超时保存检查点，不自动成功）。
         */
        public String decide(Crash previous, Crash current,
                             boolean newCrashIntroduced) {
            if (newCrashIntroduced) return "ROLLBACK";
            if (!attempts.isEmpty()
                    && attempts.get(attempts.size() - 1).timedOut)
                return "CHECKPOINT";
            if (previous != null && current != null
                    && previous.found && current.found
                    && (!previous.category.equals(current.category)
                        || !previous.deepestCause.equals(current.deepestCause)
                        || !previous.firstAppFrame.equals(current.firstAppFrame)))
                return "REDIAGNOSE";
            String key = current != null && current.found
                    ? rootCauseKey(current)
                    : attempts.isEmpty() ? ""
                        : attempts.get(attempts.size() - 1).rootCauseKey;
            if (!key.isEmpty() && consecutiveSameCauseFailures(key) >= 3)
                return "STOP_DEEP_DIAGNOSIS";
            return "CONTINUE";
        }

        public String toText() {
            StringBuilder sb = new StringBuilder(
                "roundId\tbaselineHash\tcandidateHash\thypothesisId\trootCauseKey\tlogHash\tchangedFiles\tpatchDiff\tbuild\tinstall\tlaunch\tsnapshotId\tnote\n");
            for (Attempt a : attempts) sb.append(a.toLine()).append('\n');
            return sb.toString();
        }
    }

    // ---------- 原始日志只追加归档 + 文件快照回滚 ----------

    public static String sha256(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(data == null ? new byte[0] : data);
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b & 0xff));
            return sb.toString();
        } catch (Exception e) { return ""; }
    }

    public static String sha256File(File f) {
        try (FileInputStream in = new FileInputStream(f)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[8192]; int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest()) sb.append(String.format("%02x", b & 0xff));
            return sb.toString();
        } catch (Exception e) { return ""; }
    }

    /**
     * 原始日志只追加归档：文件已存在绝不覆盖，追加带边界头的一段；
     * 返回归档后文件 sha256。AI 摘要不能替代原始证据。
     */
    public static final long RAW_LOG_CAP_BYTES = 8L * 1024 * 1024;
    public static String appendRawLog(File archive, String header,
                                      String rawLog) throws Exception {
        if (archive.getParentFile() != null) archive.getParentFile().mkdirs();
        if (archive.isFile() && archive.length() > RAW_LOG_CAP_BYTES) {
            File rotated = new File(archive.getParentFile(),
                    archive.getName() + ".1");
            if (rotated.exists() && !rotated.delete())
                throw new Exception("原始日志轮转删除旧段失败: " + rotated);
            if (!archive.renameTo(rotated))
                throw new Exception("原始日志轮转失败: " + archive);
        }
        boolean exists = archive.isFile() && archive.length() > 0;
        try (FileOutputStream out = new FileOutputStream(archive, true)) {
            String head = (exists ? "\n" : "")
                    + "===== " + (header == null ? "" : header) + " =====\n";
            out.write(head.getBytes(StandardCharsets.UTF_8));
            out.write((rawLog == null ? "" : rawLog)
                    .getBytes(StandardCharsets.UTF_8));
            out.flush();
            out.getFD().sync();
        }
        return sha256File(archive);
    }

    /** 文件快照：相对路径 -> sha256（只记文件，目录结构由路径表达）。 */
    static File underRoot(File root, String rel) throws Exception {
        if (root == null || rel == null || rel.trim().isEmpty())
            throw new Exception("快照路径为空");
        File base = root.getCanonicalFile();
        File f = new File(base, rel).getCanonicalFile();
        String bp = base.getPath(), fp = f.getPath();
        if (!fp.equals(bp) && !fp.startsWith(bp + File.separator))
            throw new Exception("快照路径越界拒绝: " + rel);
        return f;
    }
    public static Map<String, String> snapshotHashes(File root,
                                                     List<String> relFiles) {
        Map<String, String> map = new LinkedHashMap<String, String>();
        if (relFiles != null) for (String rel : relFiles) {
            File f;
            try { f = underRoot(root, rel); }
            catch (Exception e) { map.put(rel, "REJECTED"); continue; }
            map.put(rel, f.isFile() ? sha256File(f) : "ABSENT");
        }
        return map;
    }

    /** 备份指定文件到快照目录（保留相对路径）；返回快照哈希表。 */
    public static Map<String, String> backupFiles(File root, File snapDir,
                                                  List<String> relFiles)
            throws Exception {
        Map<String, String> map = snapshotHashes(root, relFiles);
        for (String rel : map.keySet()) {
            if ("REJECTED".equals(map.get(rel)))
                throw new Exception("快照路径越界拒绝: " + rel);
            if ("ABSENT".equals(map.get(rel))) continue;
            File src = underRoot(root, rel);
            File dst = underRoot(snapDir, rel);
            if (dst.getParentFile() != null) dst.getParentFile().mkdirs();
            copy(src, dst);
        }
        return map;
    }

    /**
     * 回滚到快照：恢复备份文件，快照时不存在的文件删除；
     * 返回回滚后哈希表，调用方与快照哈希比对确认差异一致。
     */
    public static Map<String, String> rollbackFiles(File root, File snapDir,
            Map<String, String> snapshot) throws Exception {
        for (Map.Entry<String, String> e : snapshot.entrySet()) {
            File dst = underRoot(root, e.getKey());
            if ("ABSENT".equals(e.getValue())) {
                if (dst.isFile() && !dst.delete())
                    throw new Exception("回滚删除失败: " + e.getKey());
            } else {
                File src = underRoot(snapDir, e.getKey());
                if (!src.isFile())
                    throw new Exception("快照文件缺失: " + e.getKey());
                if (dst.getParentFile() != null) dst.getParentFile().mkdirs();
                copy(src, dst);
            }
        }
        return snapshotHashes(root, new ArrayList<String>(snapshot.keySet()));
    }

    private static void copy(File src, File dst) throws Exception {
        try (FileInputStream in = new FileInputStream(src);
             FileOutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[8192]; int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush(); out.getFD().sync();
        }
    }
}
