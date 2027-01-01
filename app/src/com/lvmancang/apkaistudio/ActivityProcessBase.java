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
 * v9.1.1 巨石拆分（纯重构，行为零变化）：进程/su/杀进程确认层。
 * 自 MainActivity 逐字搬移为抽象基类，MainActivity 继承之；
 * flightLog/flightLogSync 由 MainActivity 实现。
 */
abstract class ActivityProcessBase extends Activity {
    abstract void flightLog(String cat, String msg);
    abstract void flightLogSync(String cat, String msg);
    static final String[] SU_PATHS = {"su", "/system/bin/su",
            "/system/xbin/su", "/sbin/su", "/data/adb/magisk/su",
            "/debug_ramdisk/su"};
    volatile String workingSu = null;
    String suProbeLog = "";
    long suProbeFailedAt = 0;

    final ConcurrentHashMap<String, Process> runningProcs =
            new ConcurrentHashMap<String, Process>();
    final ThreadLocal<String> currentCallId = new ThreadLocal<String>();
    final ThreadLocal<String> currentCallKind = new ThreadLocal<String>();
    /**
     * callAsync 状态机（纯逻辑，桌面可测）：QUEUED/RUNNING，终结即删条目。
     * 关键竞态：cancelCall 与 Runnable 启动必须在同一把锁内决胜——
     * 排队中取消时 cancel() 在锁内原子认领终结（删状态），Runnable 之后
     * tryStart 必失败、绝不复活执行；若 Runnable 先转 RUNNING，cancel()
     * 只标记 cancelled 并由 Runnable 自己终结回调。回调只发一次由
     * claimFinish/cancel 认领保证。cancelled 只含在途调用，终结一并清理。
     */
    static class CallGate extends ProcessManager.CallGate {}

    final CallGate callGate = new CallGate();
    /** 同一工作区解包/快照操作串行锁注册表（纯逻辑，桌面可测）。 */
    static class WsLocks extends ProcessManager.WsLocks {}

    /**
     * 进程树终止未确认登记（纯逻辑，桌面可测）：登记存活 pid，状态查询时
     * 剔除已死者；登记非空期间 JS 不启动下一任务，直到确认全灭。
     */
    static class UnconfirmedKills extends ProcessManager.UnconfirmedKills {}


    /**
     * 工具输出里的未确认停止标记净化：shell/文件内容原样带
     * [[UNCONFIRMED_STOP]] 时 JS 按子串误触发闸门。桥回调前把结果里
     * 已有的标记改写成带后缀的原文标注，真标记只由 Java 在确认未
     * 终止时于末尾追加一处，JS 子串判定不会被工具输出伪触发。
     */
    static String sanitizeStopMarker(String r){return CrashLog.sanitizeStopMarker(r);}
    static String launchVerdict(String a,String b,String c,String d){return CrashLog.launchVerdict(a,b,c,d);}
    static boolean containsPkgToken(String a,String b){return CrashLog.containsPkgToken(a,b);}
    static String findCrashSegment(String a,String b,long c){return CrashLog.findCrashSegment(a,b,c);}
    static boolean logcatWindowCovers(String a,long b,int c){return CrashLog.logcatWindowCovers(a,b,c);}
    final UnconfirmedKills unconfirmedKills = new UnconfirmedKills();
    // callId -> 未知哨兵 id 集合：同 call 多条命令各登记各的哨兵，
    // 后一条不得覆盖/清掉前一条未确认登记（否则闸门被绕过）；
    // 二次确认成功只清同 pgid 的哨兵
    final ConcurrentHashMap<String, java.util.Set<Integer>>
            unknownByCall =
            new ConcurrentHashMap<String, java.util.Set<Integer>>();
    // 标记哨兵 id -> 沙箱 work 路径：killConfirmStatus 轮询时重跑
    // suMarker 复查自清，不必干等 120 秒超时/手工放行（v4.4.26，
    // 旧版 pgid=0 标记哨兵只能超时/手工，任务被闸门拖死）
    final ConcurrentHashMap<Integer, String> unknownMarkerBySid =
            new ConcurrentHashMap<Integer, String>();

    static String sha256Hex(File f) throws Exception { return WorkspaceController.sha256Hex(f); }

    /**
     * 复核 _splits/.merged 是否名副其实（纯文件逻辑在 SplitMerge，
     * 桌面可测）：逐 split 文件核对工作区内容（dex 重编号后以任一
     * classes*.dex 命中为准、lib .so 以任一 split 版本为准、其余
     * 须一致、空目录须存在、链接未合并算问题），Manifest 仍声明
     * split 也算未完全合并。见标记就报 OK 是假成功。
     */
    static java.util.List<String> verifyMergedSplits(File ws) {
        return SplitMerge.verify(ws);
    }

    /** 本次调用出现过进程树终止未确认（回调结果须带未确认停止标记）。 */
    final ConcurrentHashMap<String, Boolean> unconfirmedCallIds =
            new ConcurrentHashMap<String, Boolean>();
    /** 必须早于页面加载：任务恢复会读这些文件的指纹。 */
    void recoverTransactions() {
        // 9.0.14 孤儿 PREPARED 对账：上次进程被杀留下的未定稿事务标
        // NEEDS_RECOVERY 并提示，不静默当已提交/未发生
        try {
            File projects = new File(storageRoot(), "projects");
            File[] wss = projects.listFiles();
            int orphans = 0;
            if (wss != null) for (File ws : wss) {
                File snaps = new File(ws, ".snapshots");
                File[] dirs = snaps.listFiles();
                if (dirs == null) continue;
                for (File dir : dirs) {
                    File ledger = new File(dir, "mutation-ledger.tsv");
                    if (!ledger.isFile() || ledger.length() > 8L * 1024 * 1024) continue;
                    String text = new String(java.nio.file.Files.readAllBytes(
                            ledger.toPath()), "UTF-8");
                    for (String[] c : WorkspaceMutation.orphanPrepared(text)) {
                        String line = WorkspaceMutation.ledgerLine(c[0], c[1], c[2],
                                c[3], c[4], c[5],
                                WorkspaceMutation.sha256File(new File(c[4])),
                                System.currentTimeMillis(), "NEEDS_RECOVERY",
                                "启动对账：PREPARED 无定稿，副作用不确定");
                        java.io.FileOutputStream fos =
                                new java.io.FileOutputStream(ledger, true);
                        try { fos.write(line.getBytes("UTF-8")); fos.getFD().sync(); }
                        finally { fos.close(); }
                        orphans++;
                        flightLog("TX", "孤儿事务 NEEDS_RECOVERY " + c[3] + " " + c[4]);
                    }
                }
            }
            if (orphans > 0)
                android.widget.Toast.makeText(this, "有 " + orphans
                        + " 个上次中断的事务待核查（NEEDS_RECOVERY，见快照台账）",
                        android.widget.Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            flightLog("TX", "孤儿事务对账失败 " + e);
        }
        try {
            // 9.0.15 文件级备份启动恢复：清临时残留、中断回滚标 NEEDS_RECOVERY
            flightLog("TX", "文件级备份恢复: " + FileBackupStore.recover(
                    new File(getFilesDir(), "transactions")));
        } catch (Exception e) {
            flightLog("TX", "文件级备份恢复失败 " + e);
        }
        try {
            for (String s : FileTransaction.recover(new File(getFilesDir(), "tx"))) {
                flightLog("TX", "上次中断的多文件修改：" + s);
                android.widget.Toast.makeText(this, "上次中断的多文件修改：" + s, android.widget.Toast.LENGTH_LONG).show();
            }
        } catch (Exception e) {
            flightLog("TX", "事务恢复失败 " + e);
            android.widget.Toast.makeText(this, "上次中断的修改恢复失败：" + e.getMessage(), android.widget.Toast.LENGTH_LONG).show();
        }
    }

    void checkInterrupted() throws InterruptedException {
        String cid = currentCallId.get();
        if (Thread.currentThread().isInterrupted()
                || (cid != null && callGate.isCancelled(cid)))
            throw new InterruptedException("已取消");
    }
    boolean isCancelledCall() {
        String cid = currentCallId.get();
        return Thread.currentThread().isInterrupted()
                || (cid != null && callGate.isCancelled(cid));
    }

    static class CmdResult {
        String out = "", err = "";
        int exit = -1;
        boolean timeout = false;
        boolean truncated = false;
        /** 被取消中断：out/err 为已输出部分，调用方必须如实报告而非丢弃。 */
        boolean cancelled = false;
        /** 超时/取消后进程树已确认终止（waitFor 返回且子孙进程不在）。 */
        boolean killedConfirmed = false;
    }
    static final int CMD_OUT_CAP = 1000000;
    static String setsidPath() { return ProcessController.setsidPath(); }
    static String[] wrapSetsid(String[] argv) { return ProcessController.wrapSetsid(argv); }
    static int processPid(Process p) { return ProcessController.processPid(p); }
    static int[] procStat(int pid) { return ProcessController.procStat(pid); }
    static java.util.List<Integer> descendantPids(int rootPid) {
        return ProcessController.descendantPids(rootPid);
    }
    void killProcessTree(Process p) {
        if (p == null) return;
        int pid = processPid(p);
        java.util.List<Integer> desc = pid > 0
                ? descendantPids(pid) : new ArrayList<Integer>();
        int pgid = -1;
        if (pid > 0) { int[] st = procStat(pid); if (st != null) pgid = st[1]; }
        int myPgid = -1;
        try {
            int[] self = procStat(android.os.Process.myPid());
            if (self != null) myPgid = self[1];
        } catch (Exception ignored) {}
        for (int d : desc) {
            try { android.os.Process.sendSignal(d, 9); } catch (Exception ignored) {}
        }
        try { p.destroyForcibly(); } catch (Exception ignored) {}
        if (pid > 0) {
            try { android.os.Process.sendSignal(pid, 9); } catch (Exception ignored) {}
        }
        final StringBuilder killCmd = new StringBuilder("kill -9");
        boolean any = false;
        if (pgid > 0 && pgid == pid && pgid != myPgid) {
            killCmd.append(" -- -").append(pgid); any = true;
        }
        for (int d : desc) { killCmd.append(' ').append(d); any = true; }
        if (pid > 0) { killCmd.append(' ').append(pid); any = true; }
        if (!any) return;
        killCmdAsync(killCmd.toString());
    }
    /** sh + su 双路补杀（异步，不阻塞确认等待；su 杀 root 子进程靠它）。 */
    void killCmdAsync(final String cmd) {
        final String su = workingSu;
        new Thread(new Runnable() {
            public void run() {
                try {
                    Process k = Runtime.getRuntime().exec(new String[]{"sh", "-c", cmd});
                    k.waitFor(1500, TimeUnit.MILLISECONDS);
                    k.destroyForcibly();
                } catch (Exception ignored) {}
                if (su != null) {
                    try {
                        Process k = Runtime.getRuntime().exec(
                                new String[]{su, "-c", cmd});
                        k.waitFor(3000, TimeUnit.MILLISECONDS);
                        k.destroyForcibly();
                    } catch (Exception ignored) {}
                }
            }
        }).start();
    }
    static boolean procAlive(int pid) { return ProcessController.procAlive(pid); }
    /** /proc/<pid>/stat starttime（字段22），pid 复用校验用；读不到返回 0。 */
    static long procStartTime(int pid) { return ProcessController.procStartTime(pid); }
    /** 同进程组存活成员（setsid 后 pgid=主 pid；主进程死后子进程被收养仍可按组找）。 */
    static java.util.List<Integer> pgidMembers(int pgid) { return ProcessController.pgidMembers(pgid); }
    /** /proc 可扫描（自身 stat 可读且目录可列）；不可扫时枚举结果不可信。 */
    static boolean procScanOk() { return ProcessController.procScanOk(); }
    /**
     * root 进程组同步补杀+确认（su 视角扫 /proc）：应用 uid 在
     * hidepid 下看不见 root 子进程，procAlive=false 不能证明 root
     * 子进程已死（假确认）。setsid 时 pgid=主 pid，su 按组 kill 后
     * 扫组内非僵尸成员。返回 TRUE=组内无存活，FALSE=仍有存活，
     * null=su 不可用/超时/异常（未知，不得当已确认）。
     */
    Boolean suGroupKillAndCheck(int pgid,
                                        java.util.List<Integer> known) {
        String su = workingSu;
        if (su == null || pgid <= 0) return null;
        // 最后一道闸：组号等于工坊自身 pid/pgid 时绝不按组 kill
        try {
            int selfPid = android.os.Process.myPid();
            int[] selfSt = procStat(selfPid);
            if (pgid == selfPid || (selfSt != null && pgid == selfSt[1]))
                return null;
        } catch (Exception ignored) {}
        StringBuilder pids = new StringBuilder();
        if (known != null) for (int d : known)
            if (d > 0) pids.append(' ').append(d);
        // v4.4.26 快扫描：先只扫不杀（无存活直接确认，不再每条命令
        // 无条件 kill+sleep 1+逐 proc fork cat）；shell 内建 read 读
        // stat 零 fork。旧脚本逐 proc $(cat) 在大任务负载下经常超
        // 4 秒超时返回未知 -> 整单拒绝+停止闸门+Agent 中断。
        String scanGroup = "alive=0;for d in /proc/[0-9]*;do "
                + "read -r s <$d/stat 2>/dev/null||continue;"
                + "rest=${s##*) };set -- $rest;"
                + "if [ \"$3\" = \"" + pgid + "\" ]&&[ \"$1\" != Z ]"
                + "&&[ \"$1\" != X ];then alive=1;break;fi;done;";
        String scanKnown = pids.length() == 0 ? ""
                : "if [ $alive = 0 ];then for pid in" + pids + ";do "
                  + "read -r s </proc/$pid/stat 2>/dev/null||continue;"
                  + "rest=${s##*) };set -- $rest;"
                  + "if [ \"$1\" != Z ]&&[ \"$1\" != X ];"
                  + "then alive=1;break;fi;done;fi;";
        String script = scanGroup + scanKnown
                + "[ $alive = 0 ]&&exit 0;"
                + "kill -9 -- -" + pgid + " 2>/dev/null;"
                + (pids.length() > 0
                    ? "kill -9" + pids + " 2>/dev/null;" : "")
                + "sleep 1;" + scanGroup + scanKnown
                + "exit $alive";
        // 未知（超时/异常）重试一次再判未确认，瞬时负载不误拒
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                Process k = Runtime.getRuntime().exec(
                        new String[]{su, "-c", script});
                try { k.getOutputStream().close(); } catch (Exception ignored) {}
                if (!k.waitFor(10000, TimeUnit.MILLISECONDS)) {
                    k.destroyForcibly();
                    flightLog("SANDBOX", "suGroup 复查超时 pgid=" + pgid
                            + " attempt=" + attempt);
                    continue;
                }
                int exit = k.exitValue();
                if (exit == 0) return Boolean.TRUE;
                if (exit == 1) return Boolean.FALSE;
                flightLog("SANDBOX", "suGroup 复查异常 exit=" + exit
                        + " pgid=" + pgid + " attempt=" + attempt);
            } catch (Exception e) {
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                    return null;
                }
                flightLog("SANDBOX", "suGroup 复查异常 " + e
                        + " pgid=" + pgid + " attempt=" + attempt);
            }
        }
        return null;
    }
    /** root env 标记补杀+确认：su 视角扫 environ 精确匹配
     *  APK_SANDBOX_WORK=<隔离 work>（标记只作 shell 变量不 export，
     *  扫描自身 environ 不含标记不误报），杀后复查。
     *  TRUE=无存活，FALSE=仍有，null=su 不可用/超时（未知）。 */
    Boolean suMarkerKillAndCheck(String markerWork) {
        String su = workingSu;
        if (su == null || markerWork == null) return null;
        String marker = "APK_SANDBOX_WORK=" + markerWork;
        String quoted = "'" + marker.replace("'", "'\\''") + "'";
        // v4.4.26 快扫描：先单个 grep -alF 扫全部 environ 找候选
        // （无候选直接确认）；候选再逐个 tr+grep -qxF 精确整行校验
        // 才杀/计数，精确性不变。旧脚本逐 proc tr|grep 两次全扫，
        // 大任务负载下经常超 6 秒超时 -> 未知 -> 拒绝+闸门+中断。
        // v4.4.27 不假确认：grep -alF 扫 environ 失败（exit>1，如
        // 不可读）或 tr|grep 精确校验失败（tr 非零/grep exit>1）
        // 一律 exit 2 未知（Java 侧重试后返回 null），绝不把
        // “扫不了”判成“无存活”返回 TRUE。grep exit 1=无候选才
        // 是真无存活。stat 读不到=进程已消失，仍跳过。
        String scan = "hits='';"
                + "files=$(grep -alF \"$APK_MARK\" /proc/[0-9]*/environ"
                + " 2>/dev/null);grc=$?;"
                + "if [ $grc -gt 1 ];then exit 2;fi;"
                + "for f in $files;do pid=${f#/proc/};"
                + "pid=${pid%/environ};[ \"$pid\" = \"$$\" ]&&continue;"
                + "read -r s </proc/$pid/stat 2>/dev/null||continue;"
                + "rest=${s##*) };set -- $rest;"
                + "if [ \"$1\" = Z ]||[ \"$1\" = X ];then continue;fi;"
                + "envv=$(tr '\\0' '\\n' <$f 2>/dev/null);trc=$?;"
                + "if [ $trc -ne 0 ];then exit 2;fi;"
                + "printf '%s\\n' \"$envv\"|grep -qxF \"$APK_MARK\";"
                + "grc=$?;if [ $grc -gt 1 ];then exit 2;fi;"
                + "if [ $grc -eq 0 ];then hits=\"$hits $pid\";fi;"
                + "done;";
        String script = "APK_MARK=" + quoted + ";" + scan
                + "[ -z \"$hits\" ]&&exit 0;"
                + "kill -9 $hits 2>/dev/null;sleep 1;" + scan
                + "[ -z \"$hits\" ]&&exit 0;exit 1";
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                Process k = Runtime.getRuntime().exec(
                        new String[]{su, "-c", script});
                try { k.getOutputStream().close(); } catch (Exception ignored) {}
                if (!k.waitFor(10000, TimeUnit.MILLISECONDS)) {
                    k.destroyForcibly();
                    flightLog("SANDBOX", "suMarker 复查超时 attempt="
                            + attempt);
                    continue;
                }
                int exit = k.exitValue();
                if (exit == 0) return Boolean.TRUE;
                if (exit == 1) return Boolean.FALSE;
                flightLog("SANDBOX", "suMarker 复查异常 exit=" + exit
                        + " attempt=" + attempt);
            } catch (Exception e) {
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                    return null;
                }
                flightLog("SANDBOX", "suMarker 复查异常 " + e
                        + " attempt=" + attempt);
            }
        }
        return null;
    }
    /**
     * 登记进程树中仍存活者到未确认登记表；无存活者且枚举可信才返回
     * true（已确认终止）。主 pid 读不到、/proc 不可扫、root 树无法经
     * su 按组确认时登记未知哨兵并返回 false，绝不假确认；闸门靠
     * killConfirmStatus 轮询、超时或手工确认（killConfirmForce）放行。
     */
    boolean registerUnconfirmed(Process p,
                                        java.util.List<Integer> knownDesc) {
        return registerUnconfirmed(p, knownDesc, false, -1);
    }
    boolean registerUnconfirmed(Process p,
            java.util.List<Integer> knownDesc, boolean rootTree, int pgid) {
        java.util.Set<Integer> alive = new java.util.HashSet<Integer>();
        int pid = p == null ? -1 : processPid(p);
        int myPid = -1;
        try { myPid = android.os.Process.myPid(); } catch (Exception ignored) {}
        boolean unknown = pid <= 0 || !procScanOk();
        if (pid > 0 && pid != myPid && procAlive(pid)) alive.add(pid);
        if (knownDesc != null) for (int d : knownDesc)
            if (d != myPid && procAlive(d)) alive.add(d);
        if (pid > 0) for (int d : descendantPids(pid))
            if (d != myPid && procAlive(d)) alive.add(d);
        // setsid 包装时 pgid=pid：主进程已死也能按组找回被收养的子进程
        if (pid > 0) for (int d : pgidMembers(pid))
            if (d != myPid) alive.add(d);
        if (rootTree) {
            if (pid > 0 && pgid == pid) {
                Boolean groupDead = suGroupKillAndCheck(pgid, knownDesc);
                if (Boolean.TRUE.equals(groupDead)) {
                    // su 视角组内无存活：只清同组残留；已逃出进程组
                    // (setsid/双 fork) 的后代 su 组查覆盖不到，保留登记，
                    // 不假确认全灭
                    java.util.Iterator<Integer> ait = alive.iterator();
                    while (ait.hasNext()) {
                        int d = ait.next().intValue();
                        int[] dst = procStat(d);
                        if (d == pgid || (dst != null && dst[1] == pgid)
                                || !procAlive(d)) ait.remove();
                    }
                    unknown = false;
                } else {
                    // 仍有 root 存活或 su 查不了：枚举不到具体 pid，
                    // 登记未知哨兵拦闸门，不假确认
                    unknown = true;
                }
            } else {
                // 无 setsid 进程组可按组确认，root 子进程在 hidepid
                // 下不可见：未知，不假确认
                unknown = true;
            }
        }
        String cid = currentCallId.get();
        if (alive.isEmpty() && !unknown) {
            // 二次确认成功：清本树已知 pid 的旧登记；未知哨兵只清
            // 同 pgid 者（同 call 先前另一棵树的未确认登记保留，
            // 不被本次成功顺带放行）。本 call 仍有未确认哨兵时
            // 保留 unconfirmedCallIds 标记，结果照带未确认标记。
            if (knownDesc != null)
                for (int d : knownDesc) unconfirmedKills.remove(d);
            if (pid > 0) unconfirmedKills.remove(pid);
            boolean stillUnknown = false;
            if (cid != null) {
                java.util.Set<Integer> sids = unknownByCall.get(cid);
                if (sids != null) {
                    java.util.Map<Integer, Integer> pg =
                            unconfirmedKills.unknownPgids();
                    for (Integer sid : new ArrayList<Integer>(sids)) {
                        Integer sp = pg.get(sid);
                        if (pgid > 0 && sp != null
                                && sp.intValue() == pgid) {
                            unconfirmedKills.remove(sid.intValue());
                            sids.remove(sid);
                        } else if (unconfirmedKills.contains(sid.intValue())) {
                            stillUnknown = true;
                        } else {
                            sids.remove(sid); // 已超时/被清，顺手收尸
                        }
                    }
                    if (sids.isEmpty()) unknownByCall.remove(cid, sids);
                }
                if (!stillUnknown) unconfirmedCallIds.remove(cid);
            }
            return !stillUnknown;
        }
        java.util.Map<Integer, Long> tokens =
                new java.util.HashMap<Integer, Long>();
        for (int d : alive) tokens.put(d, procStartTime(d));
        unconfirmedKills.addAll(tokens);
        if (unknown) {
            // 哨兵 pgid 只记 setsid 组长（pgid==子进程 pid）：无 setsid 时
            // pgid 是工坊自身应用组，后续按组 kill 会误杀同组无关进程，
            // 故记 0（不按组复查，等超时/手工放行，不假确认）
            int sid = unconfirmedKills.addUnknown(
                    System.currentTimeMillis(),
                    (pid > 0 && pgid == pid) ? pgid : 0);
            if (cid != null) {
                java.util.Set<Integer> sids = unknownByCall.get(cid);
                if (sids == null) {
                    sids = java.util.Collections.newSetFromMap(
                            new ConcurrentHashMap<Integer, Boolean>());
                    java.util.Set<Integer> prev =
                            unknownByCall.putIfAbsent(cid, sids);
                    if (prev != null) sids = prev;
                }
                sids.add(Integer.valueOf(sid));
            }
        }
        if (cid != null) unconfirmedCallIds.put(cid, Boolean.TRUE);
        flightLogSync("GATE", "未确认停止登记 pid=" + pid + " pgid=" + pgid
                + " rootTree=" + rootTree + " alive=" + alive
                + " unknown=" + unknown + " call=" + cid);
        return false;
    }
    /**
     * 沙箱确认失败强制登记未确认哨兵。不能只靠 registerUnconfirmed：
     * 组外逃逸的标记进程（root/清组）同 uid 枚举不到，组查全灭时它
     * 会判 alive 空+unknown=false 而清登记不登记，闸门被静默放行。
     * pgid&gt;0 表示进程组未确认（killConfirmStatus 可经 su 按组
     * 复查清哨兵）；pgid=0 表示标记未确认/组号不可信，只能等超时
     * 或手工确认，不拿组全灭冒充标记全灭。组号等于工坊自身
     * pid/pgid 时降为 0，绝不按组误杀自己。
     */
    void registerSandboxUnconfirmed(int pgid) {
        registerSandboxUnconfirmed(pgid, null);
    }
    void registerSandboxUnconfirmed(int pgid, String markerWork) {
        int sentinelPgid = pgid;
        if (sentinelPgid > 0) {
            try {
                int myPid = android.os.Process.myPid();
                int[] selfSt = procStat(myPid);
                if (sentinelPgid == myPid
                        || (selfSt != null && sentinelPgid == selfSt[1])
                        || setsidPath() == null)
                    sentinelPgid = 0;
            } catch (Exception ignored) { sentinelPgid = 0; }
        }
        int sid = unconfirmedKills.addUnknown(
                System.currentTimeMillis(), sentinelPgid);
        if (markerWork != null)
            unknownMarkerBySid.put(Integer.valueOf(sid), markerWork);
        String cid = currentCallId.get();
        if (cid != null) {
            java.util.Set<Integer> sids = unknownByCall.get(cid);
            if (sids == null) {
                sids = java.util.Collections.newSetFromMap(
                        new ConcurrentHashMap<Integer, Boolean>());
                java.util.Set<Integer> prev =
                        unknownByCall.putIfAbsent(cid, sids);
                if (prev != null) sids = prev;
            }
            sids.add(Integer.valueOf(sid));
            unconfirmedCallIds.put(cid, Boolean.TRUE);
        }
        flightLogSync("GATE", "沙箱未确认哨兵 sid=" + sid
                + " pgid=" + sentinelPgid
                + " marker=" + (markerWork != null) + " call=" + cid);
    }
    /**
     * JS 轮询未确认停止是否已确认：剔除已死 pid，仍有存活者再补杀一轮并
     * 返回 UNCONFIRMED；全灭返回 CONFIRMED，JS 据此解除下一任务闸门。
     * 登记超过 UnconfirmedKills.MAX_AGE_MS 仍未确认则超时放行并明示
     * CONFIRMED_TIMEOUT（未确认全灭），不永久堵死闸门。
     */
    String killConfirmStatus() {
        // 未知哨兵带 pgid 者先按组复查（su 视角）：组内全灭即清哨兵，
        // 不必干等 120 秒超时/手工放行；查不了（null）保留登记不假确认
        int myPid2 = -1, myPgid2 = -1;
        try {
            myPid2 = android.os.Process.myPid();
            int[] selfSt = procStat(myPid2);
            if (selfSt != null) myPgid2 = selfSt[1];
        } catch (Exception ignored) {}
        for (java.util.Map.Entry<Integer, Integer> e
                : unconfirmedKills.unknownPgids().entrySet()) {
            int spgid = e.getValue().intValue();
            // 防御：哨兵组号若等于工坊自身 pid/pgid（旧登记/异常），
            // 绝不按组 kill（会误杀自己与同组进程），保留登记等超时
            if (spgid <= 0 || spgid == myPid2 || spgid == myPgid2) continue;
            Boolean groupDead = suGroupKillAndCheck(spgid, null);
            if (Boolean.TRUE.equals(groupDead))
                unconfirmedKills.remove(e.getKey().intValue());
        }
        // 标记哨兵重跑 suMarker 复查：确认全灭即清，不等超时/手工
        for (java.util.Map.Entry<Integer, String> e
                : unknownMarkerBySid.entrySet()) {
            if (!unconfirmedKills.contains(e.getKey().intValue())) {
                unknownMarkerBySid.remove(e.getKey(), e.getValue());
                continue;
            }
            Boolean markerDead = suMarkerKillAndCheck(e.getValue());
            if (Boolean.TRUE.equals(markerDead)) {
                unconfirmedKills.remove(e.getKey().intValue());
                unknownMarkerBySid.remove(e.getKey(), e.getValue());
                flightLogSync("GATE", "标记哨兵复查全灭已清 sid="
                        + e.getKey());
            }
        }
        java.util.List<Integer> alive = unconfirmedKills.pruneAndList(
                new UnconfirmedKills.AliveChecker() {
                    public boolean alive(int pid, long token) {
                        return procAlive(pid)
                                && (token == 0 || procStartTime(pid) == token);
                    }
                });
        int expired = unconfirmedKills.lastExpired();
        // 收尸：超时/已清哨兵在 unknownByCall 的残留条目一并清掉，
        // 防映射泄漏与后续成功路径误判 stillUnknown
        for (java.util.Map.Entry<String, java.util.Set<Integer>> e
                : unknownByCall.entrySet()) {
            e.getValue().removeIf(sid -> !unconfirmedKills.contains(sid));
            if (e.getValue().isEmpty())
                unknownByCall.remove(e.getKey(), e.getValue());
        }
        if (alive.isEmpty()) {
            unknownMarkerBySid.clear();
            flightLogSync("GATE", expired > 0
                    ? "闸门超时放行 expired=" + expired
                    : "闸门已确认全灭放行");
            return expired > 0
                    ? "CONFIRMED_TIMEOUT 未确认停止已超时放行（登记超过 "
                      + (UnconfirmedKills.MAX_AGE_MS / 1000)
                      + " 秒仍未确认全灭，可能仍有子进程）"
                    : "CONFIRMED";
        }
        StringBuilder cmd = new StringBuilder("kill -9");
        boolean anyPid = false;
        for (int pid : alive) {
            if (pid <= 0) continue; // 未知哨兵无 pid 可杀，等超时/手工确认
            try { android.os.Process.sendSignal(pid, 9); }
            catch (Exception ignored) {}
            cmd.append(' ').append(pid);
            anyPid = true;
        }
        if (anyPid) killCmdAsync(cmd.toString());
        return "UNCONFIRMED pids=" + alive
                + (expired > 0 ? "（另有 " + expired + " 条已超时放行）" : "");
    }
    /**
     * 手工确认逃生口（JS 手动按钮接线用）：用户确认放行未确认停止
     * 闸门。明示未确认全灭，不冒充已确认终止。
     */
    String killConfirmForce() {
        int n = unconfirmedKills.forceClear();
        unknownByCall.clear();
        unknownMarkerBySid.clear();
        flightLogSync("GATE", "手工放行未确认停止闸门 清登记=" + n);
        return "CONFIRMED_FORCED 已手工确认放行未确认停止闸门（清掉登记 "
                + n + " 条，未确认进程树全灭，可能仍有子进程）";
    }
    /** 杀进程树并等待确认终止；返回 true 表示主进程已退出且子孙进程均不在。 */
    boolean killAndConfirm(Process p, long timeoutMs) {
        return killAndConfirm(p, timeoutMs, false);
    }
    boolean killAndConfirm(Process p, long timeoutMs,
                                   boolean rootTree) {
        if (p == null) return true;
        int pid = processPid(p);
        int pgid = -1;
        if (pid > 0) { int[] st = procStat(pid); if (st != null) pgid = st[1]; }
        java.util.List<Integer> desc = pid > 0
                ? descendantPids(pid) : new ArrayList<Integer>();
        killProcessTree(p);
        long deadline = System.currentTimeMillis() + timeoutMs;
        boolean mainDead = false;
        while (System.currentTimeMillis() < deadline) {
            try {
                if (p.waitFor(100, TimeUnit.MILLISECONDS)) { mainDead = true; break; }
            } catch (InterruptedException ie) {
                // 确认等待被再次中断：继续短等，不放弃确认
                if (!p.isAlive()) { mainDead = true; break; }
            } catch (Exception e) { break; }
        }
        if (!mainDead) mainDead = !p.isAlive();
        if (!mainDead) { registerUnconfirmed(p, desc, rootTree, pgid); return false; }
        // 子孙进程可能被 init 收养后继续跑：逐个确认不在（僵尸不算存活）
        while (System.currentTimeMillis() < deadline) {
            boolean anyAlive = false;
            for (int d : desc) if (procAlive(d)) { anyAlive = true; break; }
            if (!anyAlive) return registerUnconfirmed(p, desc, rootTree, pgid);
            try { Thread.sleep(80); } catch (InterruptedException ie) { /* 继续确认 */ }
        }
        for (int d : desc) if (procAlive(d)) {
            registerUnconfirmed(p, desc, rootTree, pgid);
            return false;
        }
        // 子孙已灭但同组可能有新派生者：按组复查，无存活才算确认
        return registerUnconfirmed(p, desc, rootTree, pgid);
    }
    void pumpStream(InputStream in, final StringBuilder shared,
                            final boolean[] truncFlag) {
        try {
            java.io.Reader r = new InputStreamReader(in, "UTF-8");
            char[] buf = new char[8192];
            int n;
            while ((n = r.read(buf)) > 0) {
                synchronized (shared) {
                    int room = CMD_OUT_CAP - shared.length();
                    if (room > 0) shared.append(buf, 0, Math.min(room, n));
                    if (n > room) truncFlag[0] = true;
                }
            }
        } catch (Exception ignored) {
        } finally {
            try { in.close(); } catch (Exception ignored) {}
        }
    }

    // 带超时运行命令，同时读 stdout/stderr 防管道堵死

    CmdResult runCmd(String[] argv, long timeoutMs) throws Exception {
        return runCmd(argv, timeoutMs, null);
    }
    CmdResult runCmd(String[] argv, long timeoutMs, File dir)
            throws Exception {
        checkInterrupted();
        final Process p;
        if (dir != null && dir.isDirectory()) {
            ProcessBuilder pb = new ProcessBuilder(wrapSetsid(argv));
            pb.directory(dir);
            p = pb.start();
        } else {
            p = Runtime.getRuntime().exec(wrapSetsid(argv));
        }
        // root 树（su 直接子进程）：确认终止须经 su 按组查，见 registerUnconfirmed
        final boolean rootTree = argv.length > 0 && argv[0] != null
                && (argv[0].equals(workingSu) || argv[0].equals("su")
                    || argv[0].endsWith("/su"));
        final int cmdPgid;
        {
            int pp = processPid(p);
            int[] st = pp > 0 ? procStat(pp) : null;
            // 刚 exec 时 setsid 可能还没生效、pgid 暂为应用组：有 setsid
            // 时组号终将等于主 pid，按 pid 记；无 setsid 用实际 pgid，
            // root 树确认时 pgid!=pid 会判未知不假确认
            cmdPgid = pp > 0 && setsidPath() != null ? pp
                    : st != null ? st[1] : -1;
        }
        final String cid = currentCallId.get();
        if (cid != null) runningProcs.put(cid, p);
        final StringBuilder out = new StringBuilder();
        final StringBuilder err = new StringBuilder();
        final boolean[] trunc = new boolean[1];
        Thread t1 = new Thread(new Runnable() {
            public void run() { pumpStream(p.getInputStream(), out, trunc); }
        });
        Thread t2 = new Thread(new Runnable() {
            public void run() { pumpStream(p.getErrorStream(), err, trunc); }
        });
        t1.setDaemon(true); t2.setDaemon(true);
        CmdResult r = new CmdResult();
        try {
            t1.start(); t2.start();
            try { p.getOutputStream().close(); } catch (Exception ignored) {}
            boolean done = false;
            try {
                done = p.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ie) {
                // 取消：杀进程树并确认，保留已输出部分返回（不抛掉输出），
                // 由调用方报告"已停止+已输出+kill 是否确认"。
                r.cancelled = true;
                r.killedConfirmed = killAndConfirm(p, 2500, rootTree);
                Thread.currentThread().interrupt();
            }
            if (!r.cancelled && !done) {
                r.timeout = true;
                r.killedConfirmed = killAndConfirm(p, 2500, rootTree);
            } else if (done) {
                r.exit = p.exitValue();
            }
            // 等泵线程把已输出读完（总上限约 1.5 秒，子进程霸占管道不无限等）
            long joinDeadline = System.currentTimeMillis() + 1500;
            for (Thread t : new Thread[]{t1, t2}) {
                long left = joinDeadline - System.currentTimeMillis();
                if (left <= 0) break;
                try { t.join(left); }
                catch (InterruptedException ie) {
                    r.cancelled = true;
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        } finally {
            if (cid != null) runningProcs.remove(cid, p);
            try { p.getInputStream().close(); } catch (Exception ignored) {}
            try { p.getErrorStream().close(); } catch (Exception ignored) {}
            try { p.getOutputStream().close(); } catch (Exception ignored) {}
        }
        if ((r.cancelled || r.timeout) && !r.killedConfirmed)
            r.killedConfirmed = registerUnconfirmed(p, null, rootTree, cmdPgid);
        synchronized (out) { r.out = out.toString(); }
        synchronized (err) { r.err = err.toString(); }
        // 截断只记标志，不往 out 里塞提示文字污染调用方解析（pid/JSON/Success 行）
        r.truncated = trunc[0];
        return r;
    }

    // 逐个 su 路径实测 id，必须 uid=0 才算可用；记录每个路径失败原因
    synchronized String findSu() { return findSu(false); }
    synchronized String findSu(boolean force) {
        if (workingSu != null) return workingSu;
        // 无 root 时负缓存 30 秒，避免 pidof/logcat 轮询反复逐路径探测卡死；
        // rootCheck 传 force 重新探测（用户刚授权时）。
        if (!force && suProbeFailedAt > 0
                && System.currentTimeMillis() - suProbeFailedAt < 30000)
            return null;
        StringBuilder log = new StringBuilder();
        for (String path : SU_PATHS) {
            try {
                CmdResult r = runCmd(new String[]{path, "-c", "id"}, 8000);
                if (r.cancelled) throw new RuntimeException("已取消");
                if (!r.timeout && r.out.contains("uid=0")) {
                    workingSu = path;
                    suProbeLog = log.toString();
                    return path;
                }
                String why = r.timeout ? "超时（可能在等授权弹窗）"
                        : ("exit=" + r.exit + " "
                           + (r.err.trim().isEmpty() ? r.out.trim() : r.err.trim()));
                log.append(path).append(": ").append(why).append("\n");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RuntimeException("已取消");
            } catch (Exception e) {
                if (isCancelledCall()) throw new RuntimeException("已取消");
                log.append(path).append(": ").append(e.getMessage()).append("\n");
            }
        }
        suProbeLog = log.toString();
        suProbeFailedAt = System.currentTimeMillis();
        return null;
    }

    /** 只看已确认的 su，不探测：logcat tail/轮询用，无 root 时不阻塞几十秒逐路径探测。 */
    String peekSu() { return workingSu; }

    CmdResult runSu(String cmd, long timeoutMs) throws Exception {
        return runSu(cmd, timeoutMs, null);
    }
    CmdResult runSu(String cmd, long timeoutMs, File dir)
            throws Exception {
        String su = findSu();
        if (su == null) throw new Exception("无可用 su\n" + suProbeLog);
        String eff = cmd;
        if (dir != null && dir.isDirectory())
            eff = "cd " + Sandbox.quoteShell(dir.getAbsolutePath())
                    + " || exit 127; exec sh -c "
                    + Sandbox.quoteShell(cmd);
        return runCmd(new String[]{su, "-c", eff}, timeoutMs, dir);
    }
    /** 校验显式工作区参数：须为 workspaceRoot 直属子目录（防任意 cwd）。 */
    File validWsArg(String wsArg) {
        try {
            if (wsArg == null || wsArg.trim().isEmpty()) return null;
            File f = new File(wsArg.trim());
            if (!f.isDirectory()) return null;
            String root = new File(storageRoot(), "projects")
                    .getCanonicalPath();
            String canon = f.getCanonicalPath();
            String parent = new File(canon).getParent();
            return root.equals(parent) ? new File(canon) : null;
        } catch (Exception e) { return null; }
    }

    File storageRoot() {
        File root = new File("/sdcard/APK工坊");
        if (root.mkdirs() || root.isDirectory()) {
            File probe = new File(root, ".probe");
            try {
                FileOutputStream fos = new FileOutputStream(probe);
                fos.write(1); fos.close(); probe.delete();
                return root;
            } catch (Exception e) { /* fall through */ }
        }
        File ext = getExternalFilesDir(null);
        File fallback = new File(ext, "APK工坊");
        fallback.mkdirs();
        return fallback;
    }


    String readAll(InputStream in) throws Exception { return AiConfigController.readAll(in); }
    String readAllLimited(InputStream in, int maxChars) throws Exception {
        return AiConfigController.readAllLimited(in, maxChars);
    }
    String readLineLimited(BufferedReader r, int maxChars) throws Exception {
        return AiConfigController.readLineLimited(r, maxChars);
    }


    /**
     * HTTP 请求登记/终结闸门（纯逻辑，桌面可测）：同一 id 只允许一个
     * 在途请求（重复 id 拒绝第二个，不覆盖第一个的登记）；终结回调
     * 只发一次（error 后不再补 cancelled/done）；旧请求收尾不误清
     * 新请求的登记（按令牌精确移除）。
     */
    static class HttpGate extends ProcessManager.HttpGate {}


}
