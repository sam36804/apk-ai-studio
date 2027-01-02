package com.lvmancang.apkaistudio;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** v9.1.3 补充任务专项：可控崩溃样本验证分类/账本/状态区分/停止/回滚。 */
public class V913RuntimeVerifyTest {
    static int pass = 0;
    static void ok(boolean c, String name) {
        if (!c) throw new AssertionError("FAIL " + name);
        pass++; System.out.println("PASS " + name);
    }
    static String crashLog(String exc, String caused, String frame) {
        return "1700000000.000  1234  1234 E AndroidRuntime: FATAL EXCEPTION: main\n"
            + "1700000000.000  1234  1234 E AndroidRuntime: Process: com.app.xqapp, PID: 1234\n"
            + "1700000000.000  1234  1234 E AndroidRuntime: " + exc + ": boom\n"
            + "1700000000.000  1234  1234 E AndroidRuntime:     at " + frame + "\n"
            + (caused.isEmpty() ? "" :
                "1700000000.000  1234  1234 E AndroidRuntime: Caused by: " + caused + ": root\n"
                + "1700000000.000  1234  1234 E AndroidRuntime:     at " + frame + "\n");
    }
    static RuntimeVerify.Input base() {
        RuntimeVerify.Input in = new RuntimeVerify.Input();
        in.apkBuilt = true; in.signatureOk = Boolean.TRUE;
        in.installOk = Boolean.TRUE; in.launchOk = Boolean.TRUE;
        in.crashFree = Boolean.TRUE; in.archived = Boolean.TRUE;
        in.smokeRequiredKnown = true; in.smokeRequired = false;
        in.evidenceRefs = new String[]{"apk-sha256:x","signatureProblems:[]","pm:com.x@1","pid:1","logcat:no-crash","smoke:core-path","archive-record:op1"};
        return in;
    }
    static RuntimeVerify.Attempt attempt(String id, String key, boolean failed) {
        RuntimeVerify.Attempt a = new RuntimeVerify.Attempt();
        a.roundId = id; a.rootCauseKey = key; a.hypothesisId = "H1";
        a.baselineHash = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        a.candidateHash = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
        a.logHash = "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc"; a.changedFiles.add("smali/com/app/xqapp/Main.smali");
        a.patchDiff = "-old +new"; a.buildResult = "PASS";
        a.installResult = "PASS"; a.launchResult = failed ? "FAIL" : "PASS";
        a.snapshotId = "snap-" + id;
        return a;
    }

    public static void main(String[] args) throws Exception {
        // A 状态区分：安装失败 / 签名冲突 / 设备断连 / 启动闪退 / 正常
        RuntimeVerify.Input in = base(); in.installOk = Boolean.FALSE;
        RuntimeVerify.Pipeline p = RuntimeVerify.evaluate(in);
        ok(RuntimeVerify.FAILED.equals(p.state)
            && RuntimeVerify.ERR_INSTALL_FAILED.equals(p.errorCode)
            && !p.doneAllowed, "A 安装失败 FAILED/INSTALL_FAILED 不 DONE");
        in = base(); in.installOk = Boolean.FALSE; in.signatureConflict = true;
        p = RuntimeVerify.evaluate(in);
        ok(RuntimeVerify.ERR_SIGNATURE_CONFLICT.equals(p.errorCode),
            "A 签名冲突单独错误码不归闪退");
        in = base(); in.deviceAvailable = false;
        p = RuntimeVerify.evaluate(in);
        ok(RuntimeVerify.BLOCKED.equals(p.state)
            && RuntimeVerify.ERR_DEVICE_UNAVAILABLE.equals(p.errorCode)
            && RuntimeVerify.BLOCKED.equals(p.steps[2]) && !p.doneAllowed,
            "A 设备断连 BLOCKED 不误报崩溃");
        in = base(); in.crashObserved = true; in.launchOk = Boolean.FALSE;
        in.crashFree = Boolean.FALSE;
        p = RuntimeVerify.evaluate(in);
        ok(RuntimeVerify.FAILED.equals(p.state)
            && RuntimeVerify.ERR_LAUNCH_CRASH.equals(p.errorCode)
            && RuntimeVerify.FAIL.equals(p.steps[3])
            && RuntimeVerify.FAIL.equals(p.steps[4]) && !p.doneAllowed,
            "A 安装成功启动闪退 FAILED/LAUNCH_CRASH 不 partial 不 DONE");
        in = base();
        p = RuntimeVerify.evaluate(in);
        ok(RuntimeVerify.RUNTIME_STABLE.equals(p.state) && p.doneAllowed
            && RuntimeVerify.NOT_TESTED.equals(p.steps[5]),
            "A 正常样本 RUNTIME_STABLE 冒烟未测明示");
        in = base(); in.smokeRequired = true;
        p = RuntimeVerify.evaluate(in);
        ok(!p.doneAllowed, "A 冒烟必需未测不 DONE");
        in.smokeOk = Boolean.TRUE;
        p = RuntimeVerify.evaluate(in);
        ok(RuntimeVerify.SMOKE_TEST_PASSED.equals(p.state) && p.doneAllowed,
            "A 冒烟通过 SMOKE_TEST_PASSED DONE");
        in = base(); in.launchOk = null; in.crashFree = null;
        p = RuntimeVerify.evaluate(in);
        ok(RuntimeVerify.INSTALLED.equals(p.state) && !p.doneAllowed,
            "A 只装未启动 INSTALLED 不 DONE");
        ok(Verify.FAILED.equals(Verify.installStatus(Verify.FAILED)),
            "A Verify 探活崩溃安装档位 failed");
        ok(Verify.FAILED.equals(Verify.launchStatus("", "222", "FATAL", true)),
            "A Verify 存活+崩溃段 failed");

        // B 分类全覆盖 + 正常不误判 + 证据缺失
        String[][] cases = {
            {"java.lang.VerifyError", "VERIFY_ERROR"},
            {"java.lang.NoSuchMethodError", "NO_SUCH_METHOD"},
            {"java.lang.NoClassDefFoundError", "NO_CLASS_DEF_FOUND"},
            {"java.lang.ClassNotFoundException", "CLASS_NOT_FOUND"},
            {"android.content.res.Resources.NotFoundException", "RESOURCE_NOT_FOUND"},
            {"java.lang.SecurityException", "SECURITY"},
            {"java.lang.RuntimeException", "RUNTIME_EXCEPTION"},
            {"java.lang.UnsatisfiedLinkError", "UNSATISFIED_LINK"},
            {"com.example.WeirdError", "UNKNOWN"},
        };
        for (String[] c : cases) {
            RuntimeVerify.Crash cr = RuntimeVerify.classify(
                crashLog(c[0], "", "com.app.xqapp.Main.onCreate(Main.java:10)"),
                "com.app.xqapp");
            ok(cr.found && c[1].equals(cr.category)
                && c[0].equals(cr.directException)
                && "com.app.xqapp".equals(cr.process) && "1234".equals(cr.pid),
                "B 分类 " + c[1]);
        }
        RuntimeVerify.Crash nat = RuntimeVerify.classify(
            "Fatal signal 11 (SIGSEGV), code 1 in tid 1234 (com.app.xqapp)\n",
            "com.app.xqapp");
        ok(nat.found && "FATAL_SIGNAL".equals(nat.category), "B 分类 Fatal signal");
        RuntimeVerify.Crash anr = RuntimeVerify.classify(
            "ANR in com.app.xqapp (com.app.xqapp/.Main)\nReason: Input dispatching timed out\n",
            "com.app.xqapp");
        ok(anr.found && "ANR".equals(anr.category), "B 分类 ANR");
        RuntimeVerify.Crash normal = RuntimeVerify.classify(
            "I ActivityManager: Displayed com.app.xqapp/.Main: +500ms\n"
            + "W System: ClassLoader referenced unknown path\n", "com.app.xqapp");
        ok(!normal.found && !normal.evidenceMissing, "B 正常日志不误判崩溃");
        RuntimeVerify.Crash missing = RuntimeVerify.classify("", "com.app.xqapp");
        ok(!missing.found && missing.evidenceMissing, "B 空日志证据缺失不臆造");

        // C 根因：直接 vs 最深、映射修改、基线对照、首次缺失降置信
        RuntimeVerify.Crash cr = RuntimeVerify.classify(crashLog(
            "java.lang.RuntimeException",
            "java.lang.NoSuchMethodError",
            "com.app.xqapp.Main.onCreate(Main.java:10)"), "com.app.xqapp");
        ok("java.lang.RuntimeException".equals(cr.directException)
            && "java.lang.NoSuchMethodError".equals(cr.deepestCause)
            && "NO_SUCH_METHOD".equals(cr.category),
            "C 直接异常与最深根因候选分开");
        List<String> changed = Arrays.asList("smali/com/app/xqapp/Main.smali");
        RuntimeVerify.RootCause rc = RuntimeVerify.analyze(cr, changed,
            RuntimeVerify.classify("I ok\n", "com.app.xqapp"), false);
        ok(rc.mappedToChanged && "smali/com/app/xqapp/Main.smali".equals(rc.mappedSmali)
            && "HIGH".equals(rc.confidence), "C 映射修改文件+基线未崩高置信");
        RuntimeVerify.RootCause rc2 = RuntimeVerify.analyze(cr, changed,
            RuntimeVerify.classify("I ok\n", "com.app.xqapp"), true);
        ok(rc2.evidenceMissing && !"HIGH".equals(rc2.confidence),
            "C 首次日志缺失降置信度");
        RuntimeVerify.RootCause rc3 = RuntimeVerify.analyze(missing, changed, null, true);
        ok(rc3.evidenceMissing && rc3.deepestCandidate.isEmpty()
            && "LOW".equals(rc3.confidence), "C 无日志不臆造根因");
        RuntimeVerify.RootCause rc4 = RuntimeVerify.analyze(cr,
            Collections.<String>emptyList(), null, false);
        ok(!rc4.mappedToChanged && "LOW".equals(rc4.confidence),
            "C 未映射无基线低置信");

        // D 账本：同根因 3 次停止、异常变化重新诊断、新崩溃回滚、超时检查点
        String key = RuntimeVerify.rootCauseKey(cr);
        RuntimeVerify.Ledger led = new RuntimeVerify.Ledger();
        led.add(attempt("R1", key, true));
        led.add(attempt("R2", key, true));
        ok("CONTINUE".equals(led.decide(cr, cr, false)), "D 连败2次可继续");
        led.add(attempt("R3", key, true));
        ok(led.consecutiveSameCauseFailures(key) == 3
            && "STOP_DEEP_DIAGNOSIS".equals(led.decide(cr, cr, false)),
            "D 同根因连败3次自动停止转深度诊断");
        ok(led.toText().contains("R3") && led.toText().contains(key),
            "D 账本含轮次/哈希/假设/变更/结果");
        RuntimeVerify.Crash other = RuntimeVerify.classify(crashLog(
            "java.lang.VerifyError", "",
            "com.app.xqapp.Other.go(Other.java:1)"), "com.app.xqapp");
        ok("REDIAGNOSE".equals(led.decide(cr, other, false)),
            "D 异常变化重新诊断不沿用旧假设");
        ok("ROLLBACK".equals(led.decide(cr, other, true)),
            "D 新崩溃回滚最近可复现快照");
        RuntimeVerify.Ledger led2 = new RuntimeVerify.Ledger();
        RuntimeVerify.Attempt to = attempt("R9", key, true); to.timedOut = true;
        led2.add(to);
        ok("CHECKPOINT".equals(led2.decide(cr, cr, false)),
            "D 超时保存检查点不自动成功");

        // D 原始日志只追加 + 快照回滚差异一致
        File tmp = Files.createTempDirectory("v913").toFile();
        try {
            File arch = new File(tmp, "raw.log");
            RuntimeVerify.appendRawLog(arch, "first", "LOG-A\n");
            String h1 = RuntimeVerify.sha256File(arch);
            RuntimeVerify.appendRawLog(arch, "second", "LOG-B\n");
            String text = new String(Files.readAllBytes(arch.toPath()),
                StandardCharsets.UTF_8);
            ok(text.contains("LOG-A") && text.contains("LOG-B")
                && text.indexOf("LOG-A") < text.indexOf("LOG-B")
                && !h1.equals(RuntimeVerify.sha256File(arch)),
                "D 原始日志只追加不覆盖");
            File ws = new File(tmp, "ws"); ws.mkdirs();
            File f1 = new File(ws, "smali/com/app/xqapp/Main.smali");
            f1.getParentFile().mkdirs();
            Files.write(f1.toPath(), "ORIGINAL".getBytes(StandardCharsets.UTF_8));
            List<String> rels = Arrays.asList(
                "smali/com/app/xqapp/Main.smali", "newfile.txt");
            File snap = new File(tmp, "snap");
            Map<String, String> snapHashes =
                RuntimeVerify.backupFiles(ws, snap, rels);
            Files.write(f1.toPath(), "PATCHED".getBytes(StandardCharsets.UTF_8));
            Files.write(new File(ws, "newfile.txt").toPath(),
                "NEW".getBytes(StandardCharsets.UTF_8));
            Map<String, String> after =
                RuntimeVerify.rollbackFiles(ws, snap, snapHashes);
            ok(after.equals(snapHashes)
                && "ORIGINAL".equals(new String(Files.readAllBytes(f1.toPath()),
                    StandardCharsets.UTF_8))
                && !new File(ws, "newfile.txt").exists(),
                "D 回滚后差异与快照一致（恢复+删新增）");
        } finally {
            deleteTree(tmp);
        }
        System.out.println("V913RuntimeVerifyTest PASS " + pass);
    }
    static void deleteTree(File f) {
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteTree(k);
        }
        f.delete();
    }
}
