package com.lvmancang.apkaistudio;

/** v3.8 注入模式 Java 桥层拦截桌面测试（InjectGuard 纯逻辑） */
public class InjectGuardTest {
    static int pass = 0, fail = 0;
    static final String WS = "/sdcard/apkstudio/ws1";

    static void check(String name, boolean ok) {
        if (ok) { pass++; System.out.println("PASS [inject-guard] " + name); }
        else { fail++; System.out.println("FAIL [inject-guard] " + name); }
    }
    static boolean blocked(String method, String... args) {
        return !InjectGuard.bridgeBlockReason("inject", method, args, WS)
                .isEmpty();
    }
    static boolean shellBlocked(String cmd) {
        return !InjectGuard.shellBlockReason(cmd, WS).isEmpty();
    }

    public static void main(String[] args) {
        // 改包/写文件类桥方法在注入模式全拦，改包模式/手动（空模式）放行
        String[] mutating = {"writeFile", "replaceText", "fileOp",
                "packApk", "packApkEx", "packVersion", "installApk",
                "manifestEdit", "dexReplace", "dexReplaceForce",
                "arscReplace", "replaceIcon", "mergeSplits", "screenshot",
                "testScript", "aiMemoryRebuild", "snapshotRollback",
                "snapshotClean", "openWorkspace", "reopenMerge",
                "installUpdate"};
        for (String m : mutating) {
            check("注入拦截桥方法 " + m, blocked(m, WS));
            check("改包模式放行 " + m, InjectGuard.bridgeBlockReason(
                    "pack", m, new String[]{WS}, WS).isEmpty());
            check("手动空模式放行 " + m, InjectGuard.bridgeBlockReason(
                    "", m, new String[]{WS}, WS).isEmpty());
        }
        // 只读/分析/插件相关放行
        String[] readonly = {"readFile", "readFileRange", "listDir",
                "searchWorkspaceEx", "dexSearch", "dexIndex", "dexXref",
                "methodDetail", "manifestInfo", "arscStrings", "logcat",
                "analyzeWorkspace", "compareApk", "workspaceStats",
                "buildHistory", "resourceLookup", "validateChanges",
                "snapshotBegin", "snapshotList", "snapshotChanges",
                "rootCheck", "listApps", "listProjects", "launchApp"};
        for (String m : readonly)
            check("注入放行只读桥方法 " + m, !blocked(m, WS));
        // appAction 只放行 forceStop/launch
        check("appAction forceStop 放行", !blocked("appAction",
                "forceStop", "com.a", ""));
        check("appAction launch 放行", !blocked("appAction",
                "launch", "com.a", ""));
        check("appAction clearData 拦截", blocked("appAction",
                "clearData", "com.a", ""));
        check("appAction install 拦截", blocked("appAction",
                "install", "com.a", "/x.apk"));

        // run_command 拦截：与前端一致 + 更严项
        String[] badCmds = {
                "pm install /sdcard/x.apk",
                "pm uninstall com.a",
                "cmd package clear com.a",
                "pm suspend com.a",
                "rm -rf " + WS + "/classes.dex",
                "mv " + WS + "/a.txt /tmp/a.txt",
                "cp /tmp/a.txt " + WS + "/a.txt",
                "cp " + WS + "/a.txt /sdcard/a.txt",
                "cp " + WS + "/a.txt /tmp/../sdcard/a.txt",
                "echo hi > " + WS + "/a.txt",
                "cat x >> /sdcard/y",
                "sed -i s/a/b/ " + WS + "/a.txt",
                "dd if=/dev/zero of=" + WS + "/x",
                "unzip /sdcard/x.apk -d /tmp/x",
                "zip -r /tmp/x.zip " + WS,
                "apksigner sign --ks k x.apk",
                "aapt2 link -o x.apk",
                "curl -o /tmp/x https://example.com/x",
                "wget https://example.com/x",
                "mkdir " + WS + "/sub",
                "chmod 777 " + WS + "/a.txt",
                "settings put global x 1",
                "setprop x 1",
                "su -c 'pm install /sdcard/x.apk'",
                "sh -c \"rm " + WS + "/a.txt\"",
                "busybox rm " + WS + "/a.txt",
                "sudo -u root rm " + WS + "/a.txt",
                "timeout 5 rm " + WS + "/a.txt",
                "find " + WS + " -name '*.txt' -delete",
                "find " + WS + " -exec rm {} \\;",
                "cat /sdcard/x.sh | sh",
                "python3 /sdcard/evil.py",
                "python3 -c 'import os; os.system(\"id\")'",
                "echo $(rm " + WS + "/a.txt)",
                "$CMD " + WS + "/a.txt",
                "content delete --uri content://x",
                "am instrument -w com.a/.Test",
                "tar xf /sdcard/x.tar -C /tmp",
                "tar -czf /tmp/x.tgz " + WS,
                "eval rm " + WS + "/a.txt",
                "logcat -d; pm install /sdcard/x.apk",
                "cat " + WS + "/a.txt && rm " + WS + "/a.txt",
                "xargs rm < /tmp/list",
                "tee " + WS + "/a.txt",
                "truncate -s 0 " + WS + "/a.txt",
        };
        for (String c : badCmds)
            check("注入拦截命令: " + c, shellBlocked(c));

        String[] goodCmds = {
                "cat " + WS + "/AndroidManifest.xml",
                "grep -r foo " + WS,
                "ls -la " + WS,
                "logcat -d -t 3000 | grep -iE \"BRIDGE_OK|INJECTED\"",
                "am force-stop com.a",
                "am start -n com.a/.MainActivity",
                "pm list packages",
                "pm path com.a",
                "dumpsys package com.a",
                "md5sum " + WS + "/classes.dex",
                "sha256sum " + WS + "/classes.dex",
                "unzip -l /sdcard/x.apk",
                "unzip -p /sdcard/x.apk AndroidManifest.xml | head",
                "aapt2 dump badging /sdcard/x.apk",
                "tar tf /sdcard/x.tar",
                "cp " + WS + "/classes.dex /tmp/classes.dex",
                "cp " + WS + "/classes.dex /data/local/tmp/classes.dex",
                "grep 'a>b' " + WS + "/a.txt",
                "cat " + WS + "/a.txt 2>/dev/null",
                "echo hello",
                "getprop ro.build.version.release",
                "pidof com.a",
                "su -c 'logcat -d -t 100'",
                "find " + WS + " -name '*.dex'",
                "python3 -c 'print(1+1)'",
                "curl https://example.com/x",
                "wget -O - https://example.com/x",
        };
        for (String c : goodCmds)
            check("注入放行只读命令: " + c, !shellBlocked(c));

        check("空命令拦截", shellBlocked(""));
        check("runShellTimeout 桥拦截写命令", blocked("runShellTimeout",
                "pm install /x.apk", "true", "60"));
        check("runShellTimeout 桥放行只读", !blocked("runShellTimeout",
                "logcat -d -t 10", "true", "30"));

        System.out.println("----\ninject-guard: " + pass + " pass / "
                + fail + " fail");
        if (fail > 0) System.exit(1);
    }
}
