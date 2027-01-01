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
 * v9.1.1 巨石拆分（纯重构，行为零变化）：自 MainActivity.Bridge 逐字搬移。
 * host 为所属 MainActivity；原内类对外部类的引用改走 host.，桥接口语义不变。
 */
abstract class BridgeShellSandbox extends BridgeBundle {
    BridgeShellSandbox(MainActivity host) { super(host); }
    @JavascriptInterface
    public String runShellTimeout(String cmd, boolean root, int sec) {
        return runShellTimeout(cmd, root, sec, "");
    }
    public String runShellTimeout(String cmd, boolean root, int sec,
                                  String wsArg) {
        // shell 可能改 active 工作区任意文件：与打包/编辑同一把锁，
        // 执行期间打包等操作串行等待（可中断取消等待方）。
        // v7.4.0 cwd 默认当前工作区（active 优先，其次 JS 传的
        // wsPath 校验后），不再落 / 报 Permission denied。
        Snapshot.Active a = activeSnap.current();
        File cwd = !a.isEmpty() ? new File(a.ws) : host.validWsArg(wsArg);
        if (cwd != null && !cwd.isDirectory()) cwd = null;
        java.util.concurrent.locks.ReentrantLock lock = null;
        String lockWsPath = !a.isEmpty() ? a.ws
                : cwd != null ? cwd.getAbsolutePath() : null;
        if (lockWsPath != null) {
            try { lock = lockWs(lockWsPath); }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return "ERROR: 已取消（等待同工作区锁时取消，命令未执行）";
            }
        }
        try { return runShellTimeoutLocked(cmd, root, sec, cwd); }
        finally { if (lock != null) lock.unlock(); }
    }
    String runShellTimeoutLocked(String cmd, boolean root,
                                         int sec, File cwd) {
        try {
            if (cmd == null || cmd.trim().isEmpty()) return "ERROR: 命令为空";
            host.checkInterrupted();
            // 执行前整区捕获（同一快照一次）；捕获失败命令不执行
            String snapNote = captureWorkspaceForShell(cwd);
            int s = Math.max(1, Math.min(3600, sec));
            MainActivity.CmdResult r = root ? host.runSu(cmd, s * 1000L, cwd)
                    : host.runCmd(new String[]{"sh", "-c", cmd}, s * 1000L, cwd);
            StringBuilder body = new StringBuilder(
                    host.sanitizeStopMarker(r.out));
            if (!r.err.trim().isEmpty())
                body.append("\n[stderr]\n")
                        .append(host.sanitizeStopMarker(r.err));
            StringBuilder footer = new StringBuilder();
            if (r.cancelled)
                footer.append(r.killedConfirmed
                        ? "\n[已停止：以上为已输出部分，进程树已确认终止]"
                        : "\n[未确认停止：以上为已输出部分，进程树终止未确认"
                          + "（可能仍有子进程），确认终止前不会开始下一任务]");
            if (r.timeout)
                footer.append("\n[超时 ").append(s).append(" 秒，")
                        .append(r.killedConfirmed
                                ? "进程树已确认终止，以上为已输出部分]"
                                : "未确认停止：进程树终止未确认（可能仍有子进程），"
                                  + "以上为已输出部分，确认终止前不会开始下一任务]");
            if (r.truncated)
                footer.append("\n[输出过长，保存部分已截断]");
            footer.append("\n[exit=").append(r.exit).append("]");
            footer.append("\n[cwd=").append(cwd != null
                    ? cwd.getAbsolutePath() : "(默认)").append("]");
            if (snapNote != null) footer.append("\n").append(snapNote);
            // 头尾保留 + exit 结论永远在末尾可见，不被截断吃掉
            final int CAP = 30000;
            String b = body.toString(), f = footer.toString();
            if (b.length() + f.length() <= CAP) return b + f;
            int keep = Math.max(0, CAP - f.length());
            int head = keep * 2 / 3, tail = keep - head;
            return b.substring(0, head)
                    + "\n…(截断，共 " + b.length() + " 字，省略 "
                    + (b.length() - keep) + " 字)…\n"
                    + b.substring(b.length() - tail) + f;
        } catch (InterruptedException e) { return "ERROR: 已取消（命令未执行）"; }
        catch (Exception e) {
            String m = e.getMessage();
            return "ERROR: " + (m == null ? e.getClass().getSimpleName() : m);
        }
    }

    /**
     * 真沙箱 shell（v4.4.4 第5阶段）：命令在工作区隔离副本
     * ws/.sandbox/&lt;id&gt;/work 里跑（cwd/env 指向隔离区），成功且
     * commit 时 diff 原子提交+哈希复核，失败/超时/取消丢弃隔离区
     * 并哈希校验原区未污染。与 runShellTimeout 同一把工作区锁、
     * 同一次执行前快照捕获。root 时 su -c 但 cwd/env 仍隔离区
     * （Sandbox.wrapRootCommand 显式 cd/export）。无 active 工作区
     * 明确拒绝不静默直跑——直跑请显式走 runShellTimeout
     * （前端 sandbox=false）。绝对路径写出隔离区不在保护内，
     * 结果报告明示边界与原区变化清单。
     */
    @JavascriptInterface
    /** 沙箱主进程正常退出后确认无后台子进程：setsid 时 pgid=主 pid，
     *  按组查存活；有存活杀组复查，仍活/查不了登记未确认并返回
     *  false（沙箱拒绝提交）。无 setsid 无法按组确认，不假报。 */
    boolean confirmSandboxTreeDead(Process p, boolean root,
                                           int pid, String markerWork) {
        if (!confirmSandboxGroupDead(p, root, pid)) return false;
        return confirmSandboxMarkerDead(p, root, pid, markerWork);
    }
    /** 组外逃逸（setsid/disown/覆盖 trap）env 标记确认：存活杀后
     *  复查，仍活/查不了登记未确认返回 false。正常退出拒绝提交与
     *  超时/取消杀后确认共用（v4.4.15：钩子杀逃逸不再静默确认，
     *  root 逃逸 environ 同 uid 扫不到，必须经 su 补查）。
     *  非 root 命令内 su 提权派生的后台同理扫不到：workingSu 已知
     *  （peekSu()!=null，只看已确认 su 不主动探测、不弹窗）时一律
     *  补 suMarker 检查；su 查不了（null/仍存活）登记未确认返回
     *  false 不假报。workingSu 未知保持同 uid 扫描原路径，清/改
     *  标记与命令内 su 提权后台测不到的边界由 Sandbox finish
     *  报告文案明示。 */
    boolean confirmSandboxMarkerDead(Process p, boolean root,
                                             int pid,
                                             String markerWork) {
        if (markerWork == null) return true;
        if (root || host.peekSu() != null) {
            Boolean dead = host.suMarkerKillAndCheck(markerWork);
            if (Boolean.TRUE.equals(dead)) return true;
            // 标记未确认哨兵 pgid=0：组全灭不能冒充标记全灭；
            // 带 marker 登记，闸门轮询可重跑复查自清
            host.flightLogSync("SANDBOX", "标记确认未通过 root=" + root
                    + " pid=" + pid + " suResult=" + dead);
            host.registerSandboxUnconfirmed(0, markerWork);
            return false;
        }
        java.util.List<Integer> marked = Sandbox.envMarkedPids(
                new File("/proc"), markerWork);
        if (marked.isEmpty()) return true;
        for (int d : marked) {
            try { android.os.Process.killProcess(d); }
            catch (Exception ignored) {}
        }
        // 管道/短命子进程被杀后退出可能慢（SIGPIPE 排空等）：
        // 等待放宽到 5 秒再判未确认，不误判仍在写
        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline) {
            if (Sandbox.envMarkedPids(new File("/proc"), markerWork)
                    .isEmpty()) return true;
            try { Thread.sleep(80); }
            catch (InterruptedException ie) {
                Thread.currentThread().interrupt(); break;
            }
        }
        host.flightLogSync("SANDBOX", "标记确认未通过(同uid) pid=" + pid
                + " marked=" + marked);
        host.registerUnconfirmed(p, marked, root, pid);
        return false;
    }
    boolean confirmSandboxGroupDead(Process p, boolean root,
                                            int pid) {
        // 非 root 命令内 su 提权的后台在同组也同 uid 扫不到：
        // workingSu 已知（peekSu 只看已确认 su，不主动探测弹窗）
        // 时补 suGroup 检查；未知保持同 uid 原路径，边界见
        // Sandbox finish 报告文案。
        boolean suCheck = root || host.peekSu() != null;
        if (pid <= 0) pid = host.processPid(p);
        if (pid <= 0 || host.setsidPath() == null || !host.procScanOk()) {
            host.flightLogSync("SANDBOX", "组确认无法进行 pid=" + pid
                    + " setsid=" + (host.setsidPath() != null)
                    + " procScanOk=" + host.procScanOk() + " root=" + root);
            host.registerUnconfirmed(p, null, root, pid);
            if (suCheck) host.registerSandboxUnconfirmed(0);
            return false;
        }
        int myPid = android.os.Process.myPid();
        java.util.List<Integer> alive = new java.util.ArrayList<Integer>();
        for (int d : host.pgidMembers(pid)) if (d != myPid) alive.add(d);
        if (alive.isEmpty()) {
            if (!suCheck) return true;
            Boolean dead = host.suGroupKillAndCheck(pid, null);
            if (Boolean.TRUE.equals(dead)) return true;
            host.flightLogSync("SANDBOX", "组确认未通过(无同uid存活)"
                    + " pid=" + pid + " suResult=" + dead
                    + " root=" + root);
            host.registerSandboxUnconfirmed(pid);
            return false;
        }
        // 有后台存活：杀组后复查。管道子进程（grep|head 等）
        // 被杀后排空/退出可能慢，等待放宽到 5 秒且中途补杀
        // 一轮，再判未确认，不误判仍在写拒绝提交
        host.killCmdAsync("kill -9 -- -" + pid + " 2>/dev/null");
        long deadline = System.currentTimeMillis() + 5000;
        long rekilledAt = System.currentTimeMillis() + 2000;
        while (System.currentTimeMillis() < deadline) {
            if (System.currentTimeMillis() >= rekilledAt) {
                rekilledAt = Long.MAX_VALUE;
                host.killCmdAsync("kill -9 -- -" + pid + " 2>/dev/null");
            }
            boolean any = false;
            for (int d : host.pgidMembers(pid))
                if (d != myPid && host.procAlive(d)) { any = true; break; }
            if (!any) {
                if (!suCheck) return true;
                Boolean dead = host.suGroupKillAndCheck(pid, null);
                if (Boolean.TRUE.equals(dead)) return true;
                break;
            }
            try { Thread.sleep(80); }
            catch (InterruptedException ie) {
                Thread.currentThread().interrupt(); break;
            }
        }
        host.flightLogSync("SANDBOX", "组确认未通过(杀组后仍存活/未确认)"
                + " pid=" + pid + " alive=" + alive + " root=" + root);
        host.registerUnconfirmed(p, alive, root, pid);
        if (suCheck) host.registerSandboxUnconfirmed(pid);
        return false;
    }
    public String runShellSandboxed(String cmd, boolean root, int sec,
                                    boolean commit) {
        return runShellSandboxed(cmd, root, sec, commit, "");
    }
    public String runShellSandboxed(String cmd, boolean root, int sec,
                                    boolean commit, String wsArg) {
        Snapshot.Active a = activeSnap.current();
        if (a.isEmpty()) {
            // v7.4.0 MCP 无 active 快照时用 JS 传的已选工作区
            // （校验为 projects 直属子目录）；沙箱副本 cwd 仍隔离区，
            // diff 提交保护不变，快照回滚范围明示无 active。
            File wsFile = host.validWsArg(wsArg);
            if (wsFile == null)
                return "ERROR: 沙箱无可用工作区（无 active 快照且"
                        + "未选/工作区参数不合法），无法沙箱执行"
                        + "（命令未执行）；先打开/选中工作区，"
                        + "或显式 sandbox=false 直跑";
            a = new Snapshot.Active(wsFile.getAbsolutePath(),
                    "", "", 0, 0);
        }
        java.util.concurrent.locks.ReentrantLock lock;
        try { lock = lockWs(a.ws); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "ERROR: 已取消（等待同工作区锁时取消，命令未执行）";
        }
        try { return runShellSandboxedLocked(cmd, root, sec, commit, a); }
        finally { lock.unlock(); }
    }
    String runShellSandboxedLocked(final String cmd,
            final boolean root, int sec, boolean commit,
            Snapshot.Active a) {
        String ws = a.ws;
        try {
            if (cmd == null || cmd.trim().isEmpty()) return "ERROR: 命令为空";
            host.checkInterrupted();
            String snapNote = a.id.isEmpty()
                    ? "[快照] 无 active 快照，沙箱 diff 提交仍受保护，"
                      + "但本次改动不进入快照回滚范围"
                    : captureWorkspaceForShellBound(a);
            final int s = Math.max(1, Math.min(3600, sec));
            File wsFile = new File(ws);
            File sandboxRoot = new File(wsFile, ".sandbox");
            String id = "sb" + System.currentTimeMillis() + "-"
                    + Integer.toHexString(
                            (int) (Math.random() * 0x7fffffff));
            File sandboxDir = new File(sandboxRoot, id);
            String[] argv;
            if (root) {
                String su = host.findSu();
                if (su == null)
                    return "ERROR: 无可用 su（命令未执行）\n" + host.suProbeLog;
                argv = host.wrapSetsid(new String[]{su, "-c",
                        Sandbox.wrapRootCommand(cmd,
                                new File(sandboxDir, "work"),
                                new File(sandboxDir, "home"),
                                new File(sandboxDir, "tmp"),
                                Sandbox.trapPrefixFor(new File(
                                        sandboxDir, "tmp/.bgjobs")
                                        .getAbsolutePath()))});
            } else {
                argv = host.wrapSetsid(new String[]{"sh", "-c", cmd});
            }
            Sandbox.Options opt = new Sandbox.Options();
            opt.id = id;
            opt.argv = argv;
            opt.commit = commit;
            opt.timeoutMs = s * 1000L;
            opt.cancel = new Sandbox.CancelCheck() {
                public boolean cancelled() { return host.isCancelledCall(); }
            };
            final String cid = host.currentCallId.get();
            final int[] sandboxPid = new int[]{-1};
            opt.hook = new Sandbox.ProcessHook() {
                public void onStart(Process p) {
                    sandboxPid[0] = host.processPid(p);
                    if (cid != null) host.runningProcs.put(cid, p);
                }
                public void onEnd(Process p) {
                    if (cid != null) host.runningProcs.remove(cid, p);
                }
                public boolean killAndConfirm(Process p) {
                    if (!host.killAndConfirm(p, 2500, root))
                        return false;
                    // 非 root 命令内 su 提权的同组后台 killAndConfirm
                    // 同 uid 查不到：workingSu 已知时补 su 组确认
                    // （peekSu 不主动探测弹窗），查不了登记未确认
                    if (!root && host.peekSu() != null
                            && !confirmSandboxGroupDead(p, root,
                                    sandboxPid[0]))
                        return false;
                    // 树/组已确认不等于组外逃逸已灭：标记补查杀后
                    // 复查，未确认登记闸门并返回 false，不静默放行
                    return confirmSandboxMarkerDead(p, root,
                            sandboxPid[0],
                            new File(sandboxDir, "work")
                                    .getAbsolutePath());
                }
                public boolean confirmTreeDead(Process p) {
                    return confirmSandboxTreeDead(p, root, sandboxPid[0],
                            new File(sandboxDir, "work")
                                    .getAbsolutePath());
                }
            };
            Sandbox.Result r = Sandbox.run(wsFile, sandboxRoot, cmd, opt);
            if (!r.ok || r.timeout || r.cancelled)
                host.flightLogSync("TASK_INTERRUPT", "沙箱命令未成功 root="
                        + root + " exit=" + r.exit + " timeout="
                        + r.timeout + " cancelled=" + r.cancelled
                        + " killedConfirmed=" + r.killedConfirmed
                        + " bgReason=" + r.bgReason
                        + " error=" + r.error + " " + host.memLine());
            StringBuilder body = new StringBuilder(
                    host.sanitizeStopMarker(r.stdout));
            if (!r.stderr.trim().isEmpty())
                body.append("\n[stderr]\n")
                        .append(host.sanitizeStopMarker(r.stderr));
            StringBuilder footer = new StringBuilder();
            if (r.cancelled)
                footer.append(r.killedConfirmed
                        ? "\n[已停止：以上为已输出部分，进程树已确认终止]"
                        : "\n[未确认停止：以上为已输出部分，进程树终止未确认"
                          + "（可能仍有子进程），确认终止前不会开始下一任务]");
            if (r.timeout)
                footer.append("\n[超时 ").append(s).append(" 秒，")
                        .append(r.killedConfirmed
                                ? "进程树已确认终止，以上为已输出部分]"
                                : "未确认停止：进程树终止未确认（可能仍有子进程），"
                                  + "以上为已输出部分，确认终止前不会开始下一任务]");
            if (r.truncated)
                footer.append("\n[输出过长，保存部分已截断]");
            footer.append("\n[exit=").append(r.exit).append("]");
            footer.append("\n").append(host.sanitizeStopMarker(r.report));
            if (snapNote != null) footer.append("\n").append(snapNote);
            String b = body.toString(), f = footer.toString();
            String out;
            final int CAP = 30000;
            if (b.length() + f.length() <= CAP) out = b + f;
            else {
                int keep = Math.max(0, CAP - f.length());
                int head = keep * 2 / 3, tail = keep - head;
                out = b.substring(0, head)
                        + "\n…(截断，共 " + b.length() + " 字，省略 "
                        + (b.length() - keep) + " 字)…\n"
                        + b.substring(b.length() - tail) + f;
            }
            if (!r.executed)
                return "ERROR: 沙箱拒绝执行: " + r.error + "\n" + out;
            /* 清理残留降格 partial+ok=false，但 committed 是真值：
               已提交只报 PARTIAL 已提交+残留，绝不报未提交；
               commit=false 成功但残留同样 PARTIAL 明示未落原区。 */
            if (r.partial && r.committed)
                return "PARTIAL 沙箱改动已提交（提交复核见报告），"
                        + "但隔离区清理残留未删 "
                        + r.cleanupResidue.size() + " 项: "
                        + (r.cleanupResidue.isEmpty() ? ""
                            : r.cleanupResidue.get(0))
                        + "（全部残留路径见报告）\n" + out;
            if (r.partial && r.cleanupFailed && !commit
                    && r.exit == 0 && !r.timeout && !r.cancelled
                    && r.originalChecked && r.originalUnchanged)
                return "PARTIAL commit=false 未落原区（只报告 diff），"
                        + "但隔离区清理残留未删 "
                        + r.cleanupResidue.size() + " 项: "
                        + (r.cleanupResidue.isEmpty() ? ""
                            : r.cleanupResidue.get(0))
                        + "（全部残留路径见报告）\n" + out;
            if (!r.ok)
                return "ERROR: 沙箱未成功/未提交: " + r.error + "\n" + out;
            return out;
        } catch (InterruptedException e) {
            return "ERROR: 已取消（命令未执行）";
        } catch (Exception e) {
            String m = e.getMessage();
            return "ERROR: " + (m == null ? e.getClass().getSimpleName() : m);
        }
    }



    // 分段读：offset 为字节偏移（上一段返回的 next 直接续读）。
    // 起止都对齐 UTF-8 字符边界不切中文，尽量在行尾切；
    // 返回 JSON 含 next/nextOffset/eof，桥层不截断 content。
    @JavascriptInterface
    public String readFileRange(String path, long offset, int length) {
        try {
            host.checkInterrupted();
            File f = new File(path);
            if (!f.isFile()) return "ERROR: 文件不存在";
            int len = Math.max(256, Math.min(MemoryGuard.FILE_RANGE_MAX_BYTES, length));
            long total = f.length();
            long off = Math.max(0, Math.min(offset, total));
            java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r");
            try {
                // 起点落在多字节字符中间时向前对齐到字符边界
                if (off > 0 && off < total) {
                    raf.seek(off);
                    int b = raf.read();
                    int adv = 0;
                    while (b >= 0 && (b & 0xC0) == 0x80 && adv < 3) {
                        adv++; off++;
                        if (off >= total) break;
                        raf.seek(off); b = raf.read();
                    }
                }
                int want = (int) Math.min(len, total - off);
                byte[] data = new byte[want];
                raf.seek(off);
                raf.readFully(data);
                for (byte b : data) if (b == 0) return "ERROR: 二进制文件，用十六进制查看";
                int consumed = want;
                boolean eof = off + want >= total;
                if (!eof) {
                    // 末尾不完整 UTF-8 序列退回下一段
                    int i = want - 1, cont = 0;
                    while (i >= 0 && (data[i] & 0xC0) == 0x80 && cont < 3) { i--; cont++; }
                    if (i >= 0 && (data[i] & 0x80) != 0) {
                        int lead = data[i] & 0xFF;
                        int need = lead >= 0xF0 ? 4 : lead >= 0xE0 ? 3 : lead >= 0xC0 ? 2 : 1;
                        if (want - i < need) consumed = i;
                    }
                    // 尽量在行尾切（后半段内有换行才切，保证有进展）
                    int nl = -1;
                    for (int k = consumed - 1; k >= consumed / 2; k--)
                        if (data[k] == '\n') { nl = k; break; }
                    if (nl >= 0) consumed = nl + 1;
                    if (consumed <= 0) consumed = want;
                }
                String content;
                try {
                    java.nio.charset.CharsetDecoder dec = java.nio.charset.Charset
                            .forName("UTF-8").newDecoder()
                            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT);
                    content = dec.decode(java.nio.ByteBuffer.wrap(data, 0, consumed)).toString();
                } catch (java.nio.charset.CharacterCodingException ce) {
                    return "ERROR: 不是 UTF-8 文本（可能二进制或其它编码），用十六进制查看";
                }
                // JSON 转义极端膨胀（控制字符）时缩短本段重建，
                // 保证整串不超桥上限、next 与实际 content 严格一致，
                // 绝不靠桥层切 JSON（v4.4.21）。
                while (true) {
                    long next = off + consumed;
                    JSONObject o = new JSONObject();
                    o.put("content", content);
                    o.put("offset", off);
                    o.put("total", total);
                    o.put("totalBytes", total);
                    o.put("returnedBytes", consumed);
                    o.put("next", next);
                    o.put("nextOffset", next);
                    o.put("eof", next >= total);
                    o.put("truncated", next < total);
                    String out = o.toString();
                    if (out.length() <= MemoryGuard.WEBVIEW_MAX_CHARS
                            || consumed <= 1024) return out;
                    int cut = consumed / 2;
                    while (cut > 0 && (data[cut] & 0xC0) == 0x80) cut--;
                    if (cut <= 0) return out;
                    consumed = cut;
                    content = new String(data, 0, consumed, "UTF-8");
                }
            } finally { raf.close(); }
        } catch (InterruptedException e) { return "ERROR: 已取消"; }
        catch (Exception e) { return "ERROR: " + e.getMessage(); }
    }


    @JavascriptInterface
    public String readHex(String path, long offset, int length) {
        try {
            File f = new File(path);
            // v7.5.0 length 真生效：去掉旧 256 下限（length=32
            // 曾被抬到 256 字节）；<=0 用默认 1024，上限 65536
            // （JS 工具层另限 1..2048 并校验整数）。
            int len = length <= 0 ? 1024 : Math.min(65536, length);
            long off = Math.max(0, Math.min(offset, f.length()));
            java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r");
            byte[] data = new byte[(int) Math.min(len, f.length() - off)];
            try {
                raf.seek(off);
                raf.readFully(data);
            } finally {
                try { raf.close(); } catch (Exception ignored) {}
            }
            StringBuilder sb = new StringBuilder();
            StringBuilder strs = new StringBuilder();
            for (int i = 0; i < data.length; i += 16) {
                sb.append(String.format("%08x  ", off + i));
                StringBuilder asc = new StringBuilder();
                for (int j = 0; j < 16; j++) {
                    if (i + j < data.length) {
                        int v = data[i + j] & 0xff;
                        sb.append(String.format("%02x ", v));
                        asc.append(v >= 32 && v < 127 ? (char) v : '.');
                    } else sb.append("   ");
                }
                sb.append(" |").append(asc).append("|\n");
            }
            // 可打印字符串提取（>=4）
            StringBuilder cur = new StringBuilder();
            for (byte b : data) {
                int v = b & 0xff;
                if (v >= 32 && v < 127) cur.append((char) v);
                else { if (cur.length() >= 4) strs.append(cur).append('\n'); cur.setLength(0); }
            }
            if (cur.length() >= 4) strs.append(cur);
            return sb.toString() + "\n--- 字符串 ---\n" + strs
                    + "\n[共 " + f.length() + " 字节，本段 " + off + "-" + (off + data.length) + "]";
        } catch (Exception e) { return "ERROR: " + e.getMessage(); }
    }

}
