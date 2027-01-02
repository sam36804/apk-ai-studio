package com.lvmancang.apkaistudio;

import org.json.JSONArray;

/** 桥分发表辅助：dispatchInner 已登记的异步方法名集合（与分发链逐一
 *  对应，顺序同链）、注入拦截用的参数字符串化、未知方法文案。
 *  自 MainActivity.Bridge 抽出：InjectGuard 拦截仍在分发链之前执行，
 *  本表只做未知方法提前返回（文案与原链尾一致），不改变任何已登记
 *  方法的路由与桥签名。新增 dispatch 方法时必须同步登记到此表。 */
final class BridgeDispatch {
    private BridgeDispatch() {}

    private static final java.util.Set<String> KNOWN =
            new java.util.HashSet<String>(java.util.Arrays.asList(
            "clearActiveSnapshot", "clearActiveSnapshotIf", "snapshotEnd", "killConfirmStatus",
            "killConfirmForce", "runShell", "runShellTimeout", "runShellSandboxed",
            "dexSearch", "packApk", "packApkEx", "packVersion",
            "logcat", "analyzeApk", "analyzeWorkspace", "openWorkspace",
            "reopenWorkspace", "openWorkspaceSplits", "reopenMerge", "readFile",
            "readFileRange", "writeFile", "replaceText", "listDir",
            "searchWorkspace", "searchWorkspaceEx", "fileOp", "appAction",
            "manifestInfo", "manifestEdit", "arscStrings", "arscReplace",
            "dexReplace", "dexReplaceForce", "dexContext", "replaceIcon",
            "installApk", "launchApp", "snapshotBegin", "snapshotChanges",
            "snapshotRollback", "snapshotList", "activeSnapshotInfo", "snapshotScope", "snapshotClean",
            "snapshotCleanLimits", "mergeSplits", "readHex", "rootCheck",
            "listApps", "listAppsPage", "listProjects", "checkUpdate", "downloadUpdate",
            "installUpdate", "dexIndex", "unifiedSearch", "dexXref",
            "methodDetail", "jadxDecompile", "dexkitQuery", "smaliExport",
            "smaliValidate", "smaliPatch", "arscEntries", "arscEntryEdit",
            "arscReplaceAnyLength", "arscConsistency", "compareApk", "deepAnalysis",
            "modifyAcceptance", "hookLifecycle", "workbenchReport", "finalAcceptance", "heavyIsolation",
            "previewEdits", "applyEdits", "workspaceStats", "buildHistory", "screenshot", "testScript",
            "crashAnalyze", "resourceLookup", "validateChanges", "aiMemoryRebuild",
            "captureImport", "captureLocate", "capturePlan", "captureExecute",
            "captureRecords", "captureRevoke", "captureClearImport", "captureServerGet",
            "captureServerSave", "capturePull", "capturePullConfirm", "captureQuery",
            "captureBundleCreate", "captureBundleList", "captureBundleMarkDeleted", "captureBundleTemplateGet",
            "captureBundleTemplateSave", "backupCapture", "backupMark", "backupList",
            "backupRollback", "backupKeep", "backupCleanup", "backupStatus",
            "evidenceFingerprint", "evidenceDeviceQuery", "buildLoopProfile"
    ));

    static boolean isKnown(String m) {
        return m != null && KNOWN.contains(m);
    }

    static String unknownMessage(String m) {
        return "ERROR: 未知异步方法 " + m;
    }

    /** 桥参数逐项字符串化（InjectGuard 判定用，原 dispatchInner 内联循环）。 */
    static String[] argStrings(JSONArray a) {
        String[] argStrs = new String[a.length()];
        for (int i = 0; i < a.length(); i++)
            argStrs[i] = a.optString(i);
        return argStrs;
    }
}
