package com.lvmancang.apkaistudio;

import java.util.ArrayList;
import java.util.List;

/**
 * 10.0.0 最终定版硬门禁 Java 侧纯逻辑（与 app/web/v1000.js 同口径）：
 * 十项硬门禁任一不满足 BLOCKED，评分不越门禁，不宣称正式发布。
 */
final class FinalRelease {
    static final String VERSION = "10.0.0";
    static final int VERSION_CODE = 186;

    private FinalRelease() {}

    static String state(String s) {
        if (s == null) return "NOT_TESTED";
        String u = s.toUpperCase(java.util.Locale.ROOT);
        switch (u) {
            case "PASS": case "FAIL": case "BLOCKED":
            case "NOT_TESTED": case "NOT_APPLICABLE": case "UNVERIFIED":
                return u;
            default: return "NOT_TESTED";
        }
    }

    /** 返回 PASS 或 BLOCKED\t阻断项；formalReleaseAllowed 与 JS 同口径。 */
    static String hardGate(int p0, int p1, boolean p1RiskApproved,
                           boolean falseSuccessPath,
                           boolean recoveryMayRepeatSideEffect,
                           String apkLoopDevice, String formalSignature,
                           String dataMigration, String deviceRequired,
                           String magpieTunnel,
                           boolean longRunSevereFault,
                           boolean reportArchiveMismatch) {
        List<String> b = new ArrayList<>();
        if (p0 > 0) b.add("1.未解决 P0 " + p0);
        if (p1 > 0 && !p1RiskApproved) b.add("1.未解决 P1 且无批准风险说明 " + p1);
        if (falseSuccessPath) b.add("2.存在假成功/假完成路径");
        if (recoveryMayRepeatSideEffect) b.add("3.任务恢复可能重复执行未确认副作用");
        if (!"PASS".equals(state(apkLoopDevice)))
            b.add("4.核心 APK 修改/构建/安装链路未真机验证：" + state(apkLoopDevice));
        if (!"PASS".equals(state(formalSignature)))
            b.add("5.正式签名/产物校验未通过：" + state(formalSignature));
        if (!"PASS".equals(state(dataMigration)))
            b.add("6.关键数据迁移未验证：" + state(dataMigration));
        if (!"PASS".equals(state(deviceRequired)))
            b.add("7.必需真机测试未执行：" + state(deviceRequired));
        if (!"PASS".equals(state(magpieTunnel)))
            b.add("8.Magpie/Tunnel 真实链路未测：" + state(magpieTunnel));
        if (longRunSevereFault) b.add("9.长时间测试严重故障未解释");
        if (reportArchiveMismatch) b.add("10.交付报告与证据归档不一致");
        return b.isEmpty() ? "PASS" : "BLOCKED\t" + String.join("；", b);
    }

    /** 评分钳制：六维满分 20/15/15/15/20/15，缺失/负数按 0。 */
    static int score(int functionRegression, int stateEvidence,
                     int longTask, int aiNetwork, int apkLoop,
                     int deviceStability) {
        return clamp(functionRegression, 20) + clamp(stateEvidence, 15)
                + clamp(longTask, 15) + clamp(aiNetwork, 15)
                + clamp(apkLoop, 20) + clamp(deviceStability, 15);
    }

    private static int clamp(int v, int max) {
        return Math.max(0, Math.min(max, v));
    }
}
