package com.lvmancang.apkaistudio;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
/** 9.1.5 核心状态/验收门禁/证据一致性专项（任务书 15 场景 Java 侧）。 */
public class V915FinalAcceptanceTest {
    static int pass = 0;
    static void ok(boolean c, String n) {
        if (!c) throw new AssertionError("FAIL " + n);
        pass++; System.out.println("PASS " + n);
    }
    static RuntimeVerify.Input base() {
        RuntimeVerify.Input in = new RuntimeVerify.Input();
        in.apkBuilt = true; in.signatureOk = Boolean.TRUE;
        in.installOk = Boolean.TRUE; in.launchOk = Boolean.TRUE;
        in.crashFree = Boolean.TRUE; in.archived = Boolean.TRUE;
        in.smokeRequiredKnown = true; in.smokeRequired = false;
        in.evidenceRefs = new String[]{"apk-sha256:x","signatureProblems:[]",
            "pm:com.x@1","pid:1","logcat:no-crash","","archive-record:op1"};
        return in;
    }
    static RuntimeVerify.Item item(String s, boolean req, String ref, String reason) {
        return new RuntimeVerify.Item("项", req, s, ref, reason);
    }
    public static void main(String[] args) throws Exception {
        // 1 安装成功无启动证据
        RuntimeVerify.Input in = base(); in.launchOk = null; in.crashFree = null;
        ok(!RuntimeVerify.evaluate(in).doneAllowed, "1 安装无启动证据不DONE");
        // 2 启动成功冒烟必需未执行
        in = base(); in.smokeRequired = true;
        ok(!RuntimeVerify.evaluate(in).doneAllowed, "2 冒烟必需未执行不DONE");
        // 3 签名验证失败
        in = base(); in.signatureOk = Boolean.FALSE;
        RuntimeVerify.Pipeline p = RuntimeVerify.evaluate(in);
        ok(!p.doneAllowed && RuntimeVerify.FAIL.equals(p.steps[1]), "3 签名失败不DONE");
        // 5 S5.7 归档失败
        in = base(); in.archived = Boolean.FALSE;
        ok(!RuntimeVerify.evaluate(in).doneAllowed, "5 归档失败不DONE");
        // 11 工具 verified 但 doneAllowed=false（最终入口独立判定）
        ok(!RuntimeVerify.evaluateFinal(Arrays.asList(
            item("verified", true, "", ""))).doneAllowed,
            "11 verified无证据引用不DONE");
        // 12 必需证据为空 / 空清单
        ok(!RuntimeVerify.evaluateFinal(Collections.<RuntimeVerify.Item>emptyList()).doneAllowed,
            "12 空验收清单不DONE");
        in = base(); in.evidenceRefs = new String[7];
        ok(!RuntimeVerify.evaluate(in).doneAllowed, "12 PASS缺证据引用不DONE");
        // 13 未知状态 / 大小写别名旧值
        ok(RuntimeVerify.UNKNOWN.equals(RuntimeVerify.normalizeStatus("weird"))
            && RuntimeVerify.UNKNOWN.equals(RuntimeVerify.normalizeStatus(""))
            && RuntimeVerify.UNKNOWN.equals(RuntimeVerify.normalizeStatus(null))
            && !RuntimeVerify.evaluateFinal(Arrays.asList(
                item("weird", true, "ev", ""))).doneAllowed, "13 未知状态保守阻断");
        ok(RuntimeVerify.PASS.equals(RuntimeVerify.normalizeStatus(" succeeded "))
            && RuntimeVerify.FAIL.equals(RuntimeVerify.normalizeStatus("Failed"))
            && RuntimeVerify.NOT_TESTED.equals(RuntimeVerify.normalizeStatus("unverified"))
            && RuntimeVerify.NOT_APPLICABLE.equals(RuntimeVerify.normalizeStatus("n/a")),
            "13 别名大小写归一同表");
        // 10 Java VERIFIED / JS FAILED 冲突口径：FAIL 项阻断（JS 同测）
        ok(!RuntimeVerify.evaluateFinal(Arrays.asList(
            item("VERIFIED", true, "ev1", ""), item("FAILED", true, "ev2", ""))).doneAllowed,
            "10 状态冲突FAIL阻断");
        // 14 非必需 NA 带理由通过 / 无理由阻断 / 必需 NA 阻断
        ok(RuntimeVerify.evaluateFinal(Arrays.asList(
            item("PASS", true, "ev", ""),
            item("NOT_APPLICABLE", false, "", "未定义核心路径"))).doneAllowed,
            "14 非必需NA带理由可DONE");
        ok(!RuntimeVerify.evaluateFinal(Arrays.asList(
            item("PASS", true, "ev", ""),
            item("NOT_APPLICABLE", false, "", ""))).doneAllowed,
            "14 NA缺理由阻断");
        ok(!RuntimeVerify.evaluateFinal(Arrays.asList(
            item("NOT_APPLICABLE", true, "", "理由"))).doneAllowed,
            "14 必需NA阻断");
        // 正常全项 DONE
        ok(RuntimeVerify.evaluate(base()).doneAllowed, "全项PASS+证据DONE");
        // 4/6/7/8/9/15 事务归档：成功回读/重复幂等/冲突/失败不留文件/内容一致
        File dir = Files.createTempDirectory("v915").toFile();
        String payload = "taskId=t stepId=install_apk operationId=op1\n"
            + "finalReport:\nfinalAcceptance doneAllowed=true finalState=DONE\n";
        RuntimeVerify.ArchiveResult r1 =
            RuntimeVerify.archiveFinalReport(dir, "op1-s5", payload);
        ok(r1.file.isFile() && r1.sha256.length() == 64 && !r1.idempotent,
            "归档事务落盘+哈希");
        String back = new String(Files.readAllBytes(r1.file.toPath()),
            StandardCharsets.UTF_8);
        ok(back.equals(payload) && back.contains("doneAllowed=true"),
            "15 归档内容与最终报告一致回读");
        RuntimeVerify.ArchiveResult r2 =
            RuntimeVerify.archiveFinalReport(dir, "op1-s5", payload);
        ok(r2.idempotent && r2.sha256.equals(r1.sha256), "8 重复归档同内容幂等");
        boolean conflict = false;
        try { RuntimeVerify.archiveFinalReport(dir, "op1-s5", payload + "改"); }
        catch (Exception e) { conflict = true; }
        ok(conflict && new String(Files.readAllBytes(r1.file.toPath()),
            StandardCharsets.UTF_8).equals(payload), "8 重复归档异内容冲突不覆盖");
        // 6 磁盘/目录不可写模拟：dir 是普通文件
        File notDir = new File(dir, "afile"); Files.write(notDir.toPath(), new byte[]{1});
        boolean failed = false;
        try { RuntimeVerify.archiveFinalReport(
            new File(notDir, "sub"), "op2-s5", payload); }
        catch (Exception e) { failed = true; }
        ok(failed, "6 归档目录不可用明确失败不假归档");
        // 7 进程中断模拟：残留临时文件不冒充归档，正式文件不存在时重跑成功
        File tmpResidue = new File(dir, ".op3-s5.tmp-123");
        Files.write(tmpResidue.toPath(), "半截".getBytes(StandardCharsets.UTF_8));
        ok(!new File(dir, "op3-s5.log").isFile(), "7 临时残留不冒充已归档");
        RuntimeVerify.ArchiveResult r3 =
            RuntimeVerify.archiveFinalReport(dir, "op3-s5", payload);
        ok(r3.file.isFile(), "7 中断后重跑归档成功");
        // 9 回读哈希不一致防线：篡改后同 ID 归档冲突检出
        Files.write(r3.file.toPath(), "篡改".getBytes(StandardCharsets.UTF_8));
        boolean tamper = false;
        try { RuntimeVerify.archiveFinalReport(dir, "op3-s5", payload); }
        catch (Exception e) { tamper = true; }
        ok(tamper, "9 归档被篡改哈希不一致检出");
        // 非法 recordId / 空内容拒绝
        boolean bad = false;
        try { RuntimeVerify.archiveFinalReport(dir, "../evil", payload); }
        catch (Exception e) { bad = true; }
        ok(bad, "归档ID穿越拒绝");
        bad = false;
        try { RuntimeVerify.archiveFinalReport(dir, "op4-s5", ""); }
        catch (Exception e) { bad = true; }
        ok(bad && !new File(dir, "op4-s5.log").isFile(), "空归档拒绝不留文件");
        System.out.println("V915_PASS " + pass);
    }
}
