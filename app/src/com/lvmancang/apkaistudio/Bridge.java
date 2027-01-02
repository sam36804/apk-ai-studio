package com.lvmancang.apkaistudio;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.util.Base64;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.Iterator;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.security.MessageDigest;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import io.github.libxposed.service.XposedService;
import io.github.libxposed.service.XposedServiceHelper;


/**
 * v9.1.1 巨石拆分（纯重构）：桥入口类，只保留 dispatch 分发。
 * 其余方法按职责拆到 BridgeCore/BridgeMcpHttp/.../BridgeMiscUpdate
 * 继承链各层，JS 侧 AndroidBridge 接口与语义不变。
 */
public class Bridge extends BridgeMiscUpdate {
    public Bridge(MainActivity host) { super(host); }
    String dispatch(String m, JSONArray a, String workMode,
                            String ws) throws Exception {
        long t0 = System.currentTimeMillis();
        flightOps.incrementAndGet();
        flightLast = m;
        host.flightLog("OP_START", m + " " + flightArgsSummary(a)
                + " " + host.memLine());
        try {
            String r = dispatchInner(m, a, workMode, ws);
            host.flightLog("OP_END", m + " 耗时"
                    + (System.currentTimeMillis() - t0) + "ms 结果长"
                    + (r == null ? 0 : r.length())
                    + (r != null && (r.startsWith("ERROR")
                            || r.startsWith("PARTIAL"))
                        ? " " + FlightRecorder.truncate(
                                r.replace('\n', ' '), 300) : ""));
            return r;
        } catch (Throwable e) {
            host.flightLogSync("OP_ERR", m + " 耗时"
                    + (System.currentTimeMillis() - t0) + "ms "
                    + host.memLine() + "\n"
                    + FlightRecorder.stackText(e, 25));
            if (e instanceof Exception) throw (Exception) e;
            throw new RuntimeException(e);
        } finally {
            flightOps.decrementAndGet();
        }
    }

    String dispatchInner(String m, JSONArray a, String workMode,
                            String ws) throws Exception {
        host.checkInterrupted();
        // 注入模式 Java 侧真拦截（前端拦截之外的第二道）：改包/写
        // 文件类桥方法与 shell 写命令在此拒绝，不执行、不静默。
        if (InjectGuard.isInject(workMode)) {
            String[] argStrs = BridgeDispatch.argStrings(a);
            String effWs = ws != null && !ws.isEmpty()
                    ? ws : activeSnap.current().ws;
            String block = InjectGuard.bridgeBlockReason(
                    workMode, m, argStrs, effWs);
            if (!block.isEmpty()) return "ERROR: " + block;
        }
        if (!BridgeDispatch.isKnown(m))
            return BridgeDispatch.unknownMessage(m);
        if ("clearActiveSnapshot".equals(m)) { clearActiveSnapshot(); return "OK"; }
        if ("clearActiveSnapshotIf".equals(m)) {
            clearActiveSnapshotIf(a.optString(0), a.optString(1), a.optString(2));
            return "OK";
        }
        if ("snapshotEnd".equals(m))
            return snapshotEnd(a.optString(0), a.optString(1), a.optString(2));
        if ("killConfirmStatus".equals(m)) return host.killConfirmStatus();
        if ("killConfirmForce".equals(m)) return host.killConfirmForce();
        if ("runShell".equals(m)) return runShell(a.optString(0), a.optBoolean(1));
        if ("runShellTimeout".equals(m))
            return runShellTimeout(a.optString(0), a.optBoolean(1), a.optInt(2, 60), a.optString(3));
        if ("runShellSandboxed".equals(m))
            // 注入模式只读命令也走沙箱副本且强制不提交：启发式判定
            // 漏放的写命令只污染隔离区，丢弃后原区哈希复核
            return runShellSandboxed(a.optString(0), a.optBoolean(1),
                    a.optInt(2, 60),
                    a.optBoolean(3, true)
                            && !InjectGuard.isInject(workMode),
                    a.optString(4));
        if ("dexSearch".equals(m)) return dexSearch(a.optString(0), a.optString(1), a.optString(2));
        if ("packApk".equals(m)) return packApk(a.optString(0), a.optString(1), a.optString(2), a.optInt(3));
        if ("packApkEx".equals(m)) return packApkEx(a.optString(0), a.optString(1), a.optString(2), a.optInt(3), a.optString(4), a.optString(5), a.optString(6), a.optString(7));
        if ("packVersion".equals(m)) return packVersion(a.optString(0), a.optString(1), a.optString(2), a.optInt(3));
        if ("logcat".equals(m)) return logcat(a.optString(0), a.optInt(1, 2000));
        if ("analyzeApk".equals(m)) return analyzeApk(a.optString(0));
        if ("analyzeWorkspace".equals(m)) return analyzeWorkspace(a.optString(0));
        if ("openWorkspace".equals(m)) return openWorkspace(a.optString(0), a.optString(1));
        if ("reopenWorkspace".equals(m)) return reopenWorkspace(a.optString(0), a.optString(1));
        if ("openWorkspaceSplits".equals(m)) return openWorkspaceSplits(a.optString(0), a.optString(1), a.optString(2), a.optBoolean(3));
        if ("reopenMerge".equals(m)) return reopenMerge(a.optString(0), a.optString(1));
        if ("readFile".equals(m)) return readFile(a.optString(0));
        if ("readFileRange".equals(m)) return readFileRange(a.optString(0), a.optLong(1), a.optInt(2, MemoryGuard.FILE_RANGE_MAX_BYTES));
        if ("writeFile".equals(m)) return writeFile(a.optString(0), a.optString(1));
        if ("replaceText".equals(m))
            return replaceText(a.optString(0), a.optString(1),
                    a.optString(2), a.optInt(3, 1));
        if ("listDir".equals(m)) return listDir(a.optString(0));
        if ("searchWorkspace".equals(m)) return searchWorkspace(a.optString(0), a.optString(1));
        if ("searchWorkspaceEx".equals(m)) return searchWorkspaceEx(a.optString(0), a.optString(1), a.optBoolean(2), a.optString(3));
        if ("fileOp".equals(m)) return fileOp(a.optString(0), a.optString(1), a.optString(2));
        if ("appAction".equals(m)) return appAction(a.optString(0), a.optString(1), a.optString(2));
        if ("manifestInfo".equals(m)) return manifestInfo(a.optString(0));
        if ("manifestEdit".equals(m)) return manifestEdit(a.optString(0), a.optString(1));
        if ("arscStrings".equals(m)) return arscStrings(a.optString(0), a.optString(1), a.optInt(2, 300), a.optInt(3, 0));
        if ("arscReplace".equals(m)) return arscReplace(a.optString(0), a.optString(1), a.optString(2));
        if ("dexReplace".equals(m)) return dexReplace(a.optString(0), a.optString(1), a.optString(2), false);
        if ("dexReplaceForce".equals(m)) return dexReplace(a.optString(0), a.optString(1), a.optString(2), true);
        if ("dexContext".equals(m)) return dexContext(a.optString(0), a.optString(1));
        if ("replaceIcon".equals(m)) return replaceIcon(a.optString(0), a.optString(1));
        if ("installApk".equals(m)) return installApk(a.optString(0), a.optString(1), a.optBoolean(2), a.optBoolean(3), a.length() > 4 ? Integer.valueOf(a.optInt(4, -1)) : null);
        if ("launchApp".equals(m)) return launchApp(a.optString(0));
        if ("snapshotBegin".equals(m)) return snapshotBegin(a.optString(0), a.optString(1), a.optString(2));
        if ("snapshotChanges".equals(m)) return snapshotChanges(a.optString(0), a.optString(1));
        if ("snapshotRollback".equals(m)) return snapshotRollback(a.optString(0), a.optString(1), a.optString(2));
        if ("snapshotList".equals(m)) return snapshotList(a.optString(0));
        if ("activeSnapshotInfo".equals(m)) return activeSnapshotInfo();
        if ("snapshotScope".equals(m)) return snapshotScope(a.optString(0), a.optString(1));
        if ("snapshotClean".equals(m)) return snapshotClean(a.optString(0), a.optInt(1, 5));
        if ("snapshotCleanLimits".equals(m)) return snapshotCleanLimits(a.optString(0), a.optInt(1, 10), a.optLong(2), a.optLong(3));
        if ("mergeSplits".equals(m)) return mergeSplits(a.optString(0));
        if ("readHex".equals(m)) return readHex(a.optString(0), a.optLong(1), a.optInt(2, 4096));
        if ("rootCheck".equals(m)) return rootCheck();
        if ("listApps".equals(m)) return listApps();
        if ("listAppsPage".equals(m)) return listAppsPage(
                a.optString(0), a.optInt(1, 0), a.optInt(2, 50));
        if ("listProjects".equals(m)) return listProjects();
        if ("checkUpdate".equals(m)) return checkUpdate();
        if ("downloadUpdate".equals(m))
            return downloadUpdate(a.optString(0), a.optString(1), a.optLong(2));
        if ("installUpdate".equals(m)) return installUpdate(a.optString(0));
        if ("dexIndex".equals(m)) return dexIndex(a.optString(0));
        if ("unifiedSearch".equals(m)) return unifiedSearch(a.optString(0), a.optString(1), a.optInt(2, 300));
        if ("dexXref".equals(m)) return dexXref(a.optString(0), a.optString(1), a.optString(2), a.optInt(3, 200));
        if ("methodDetail".equals(m)) return methodDetail(a.optString(0), a.optString(1), a.optString(2));
        if ("jadxDecompile".equals(m)) return jadxDecompile(a.optString(0), a.optString(1), a.optString(2), a.optString(3), a.optString(4), a.optInt(5, 0), a.optInt(6, 0));
        if ("dexkitQuery".equals(m)) return dexkitQuery(a.optString(0), a.optString(1), a.optString(2));
        if ("smaliExport".equals(m)) return smaliExport(a.optString(0), a.optString(1), a.optString(2), a.optString(3), a.optString(4));
        if ("smaliValidate".equals(m)) return smaliValidate(a.optString(0));
        if ("smaliPatch".equals(m)) return smaliPatch(a.optString(0), a.optString(1), a.optString(2), a.optString(3), a.optString(4), a.optString(5), a.optString(6));
        if ("arscEntries".equals(m)) return arscEntries(a.optString(0), a.optInt(1, 200), a.optInt(2, 0));
        if ("arscEntryEdit".equals(m)) return arscEntryEdit(a.optString(0), a.optString(1), a.optString(2));
        if ("arscReplaceAnyLength".equals(m)) return arscReplaceAnyLength(a.optString(0), a.optString(1), a.optString(2));
        if ("arscConsistency".equals(m)) return arscConsistency(a.optString(0));
        if ("compareApk".equals(m)) return compareApk(a.optString(0), a.optString(1));
        if ("deepAnalysis".equals(m)) return deepAnalysis(a.optString(0), a.optString(1), a.optString(2), a.optString(3), a.optInt(4, 50));
        if ("modifyAcceptance".equals(m)) return ModifyTransaction.validateSteps(a.optString(0)) + "\n" + ModifyTransaction.acceptance(a.optString(1));
        if ("hookLifecycle".equals(m)) return HookLifecycle.validate(a.optString(0), a.optLong(1)) + "\n" + HookLifecycle.manifest(a.optString(2), a.optString(3), a.optLong(4), a.optLong(5));
        if ("workbenchReport".equals(m)) return workbenchReport(a.optString(0));
        if ("finalAcceptance".equals(m)) return finalAcceptance(a.optString(0));
        if ("heavyIsolation".equals(m)) return heavyIsolation(a.optString(0), a.optString(1));
        if ("previewEdits".equals(m)) return previewEdits(a.optString(0));
        if ("applyEdits".equals(m)) return applyEdits(a.optString(0), a.optString(1), a.optString(2));
        if ("workspaceStats".equals(m)) return workspaceStats(a.optString(0));
        if ("buildHistory".equals(m)) return buildHistory(a.optString(0));
        if ("screenshot".equals(m)) return screenshot(a.optString(0));
        if ("testScript".equals(m)) return testScript(a.optString(0), a.optString(1));
        if ("crashAnalyze".equals(m)) return crashAnalyze(a.optString(0));
        if ("resourceLookup".equals(m)) return resourceLookup(a.optString(0), a.optString(1));
        if ("validateChanges".equals(m)) return validateChanges(a.optString(0));
        if ("aiMemoryRebuild".equals(m)) return aiMemoryRebuild(a.optString(0));
        if ("captureImport".equals(m)) return captureImport(a.optString(0), a.optString(1), a.optString(2), a.optString(3));
        if ("captureLocate".equals(m)) return captureLocate(a.optString(0), a.optString(1), a.optString(2), a.optString(3));
        if ("capturePlan".equals(m)) return capturePlan(a.optString(0));
        if ("captureExecute".equals(m)) return captureExecute(a.optString(0));
        if ("captureRecords".equals(m)) return captureRecords();
        if ("captureRevoke".equals(m)) return captureRevoke(a.optString(0));
        if ("captureClearImport".equals(m)) return captureClearImport();
        if ("captureServerGet".equals(m)) return captureServerGet();
        if ("captureServerSave".equals(m))
            return captureServerSave(a.optString(0), a.optString(1),
                    a.optBoolean(2));
        if ("capturePull".equals(m))
            return capturePull(a.optString(0), a.optString(1),
                    a.optString(2), a.optString(3));
        if ("capturePullConfirm".equals(m))
            return capturePullConfirm(a.optBoolean(0));
        if ("captureQuery".equals(m))
            return captureQuery(a.optString(0), a.optString(1));
        if ("captureBundleCreate".equals(m))
            return captureBundleCreate(a.optString(0),
                    a.optString(1), a.optString(2));
        if ("captureBundleList".equals(m))
            return captureBundleList();
        if ("captureBundleMarkDeleted".equals(m))
            return captureBundleMarkDeleted(a.optString(0));
        if ("captureBundleTemplateGet".equals(m))
            return captureBundleTemplateGet();
        if ("captureBundleTemplateSave".equals(m))
            return captureBundleTemplateSave(a.optString(0),
                    a.optBoolean(1));
        if ("backupCapture".equals(m)) return backupCapture(a.optString(0), a.optString(1), a.optString(2), a.optString(3));
        if ("backupMark".equals(m)) return backupMark(a.optString(0), a.optString(1), a.optString(2), a.optString(3));
        if ("backupList".equals(m)) return backupList(a.optString(0));
        if ("backupRollback".equals(m)) return backupRollback(a.optString(0), a.optString(1));
        if ("backupKeep".equals(m)) return backupKeep(a.optString(0), a.optString(1), a.optBoolean(2));
        if ("backupCleanup".equals(m)) return backupCleanup();
        if ("backupStatus".equals(m)) return backupStatus();
        if ("evidenceFingerprint".equals(m))
            return EvidenceFingerprint.fingerprint(a.optString(0));
        if ("evidenceDeviceQuery".equals(m))
            return evidenceDeviceQuery(a.optString(0));
        if ("buildLoopProfile".equals(m))
            return BuildLoop.profile(new java.io.File(a.optString(0)));
        return BridgeDispatch.unknownMessage(m);
    }

}
