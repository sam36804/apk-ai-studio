package com.lvmancang.apkaistudio;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 从打包失败文案里归类失败阶段和原因，供 AI 决定改什么、要不要重试。 */
final class BuildFailure {
    private static final Pattern STAGE = Pattern.compile("打包失败\\[([^\\]]+)\\]");
    final String stage, category, advice;
    /** 不改任何东西直接重试是否可能成功。 */
    final boolean retryable;

    private BuildFailure(String stage, String category, boolean retryable, String advice) {
        this.stage = stage;
        this.category = category;
        this.retryable = retryable;
        this.advice = advice;
    }

    static BuildFailure of(String message) {
        String m = message.toLowerCase(Locale.ROOT);
        Matcher s = STAGE.matcher(message);
        String stage = s.find() ? s.group(1)
                : message.contains("产物验证失败") ? "产物验证" : "未知";
        if (message.contains("已取消"))
            return new BuildFailure(stage, "CANCELLED", true, "用户或系统取消，需要时重新打包");
        if (m.contains("enospc") || m.contains("no space") || message.contains("空间不足"))
            return new BuildFailure(stage, "NO_SPACE", false, "清理 out/ 旧产物或快照后再打包");
        if (m.contains("outofmemory") || message.contains("内存不足"))
            return new BuildFailure(stage, "NO_MEMORY", true, "关闭其他应用后重试一次");
        if (stage.equals("签名"))
            return new BuildFailure(stage, "SIGNING", false, "由用户检查签名文件、别名和密码；不要改代码");
        if (stage.equals("版本号") || stage.equals("改版本号"))
            return new BuildFailure(stage, "VERSION", false, "改正 new_version_name 或 new_version_code");
        if (stage.equals("预检"))
            return new BuildFailure(stage, "INVALID_INPUT", false, "按错误信息修工作区文件，用 validate_changes 确认后再打包");
        if (stage.equals("产物验证"))
            return new BuildFailure(stage, "ARTIFACT_INVALID", false, "产物不能安装；按检查项修改后重新打包");
        return new BuildFailure(stage, "OTHER", false, "先读完整构建日志，定位原因后再改");
    }

    String text() {
        return "失败阶段: " + stage + "\n错误类别: " + category + "\n原样重试: "
                + (retryable ? "可以" : "没有用") + "\n建议: " + advice;
    }
}
