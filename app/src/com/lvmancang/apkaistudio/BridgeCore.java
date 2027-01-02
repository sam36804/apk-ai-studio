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
 * v9.1.1 巨石拆分（纯重构，行为零变化）：Bridge 核心层。
 * 持有全部桥字段与 host 引用；各职责层以继承链叠加，最终 Bridge 类
 * 只保留 dispatch。原 MainActivity.Bridge 内类方法逐字搬移，
 * 对外部类的引用改走 host.，@JavascriptInterface 接口不变。
 */
public abstract class BridgeCore {
    final MainActivity host;
    BridgeCore(MainActivity host) { this.host = host; }
    // ---- 自各职责段上移的字段（初始化顺序与原声明相对顺序一致）----
    TaskStore taskStore;
    final ConcurrentHashMap<String, Object[]> origHashCache =
            new ConcurrentHashMap<String, Object[]>();
    final ConcurrentHashMap<String, Object[]> shaCache =
            new ConcurrentHashMap<String, Object[]>();
    String pluginSyncState="unknown";
    String pluginSyncWarning="";
    boolean pluginFirstPersistFileOk=false;
    CaptureBlock.ImportResult captureLastImport = null;
    CaptureBlock.LocateResult captureLastLocate = null;
    String capturePendingText = null;
    CaptureBlock.HubItem capturePendingItem = null;
    CaptureBlock.PullPreview capturePendingPreview = null;
    boolean capturePendingById = false;
    String capturePendingVer = "";
    final android.os.Handler keepAliveHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    Runnable keepAliveStopTask;
    static final int SMALI_EXPORT_MAX_CHARS = 1000000;
    static final int SMALI_EXPORT_MAX_METHODS = 200;
    static final int SMALI_INPUT_MAX_CHARS = 2000000;
    final Object logTailLock = new Object();
    Process logTailProc = null;
    int logTailGen = 0;
    StringBuilder logTailBatch = new StringBuilder();
    Boolean personalBuildCache = null;
    class HubHttpResult {
        int status = 0;
        byte[] body = new byte[0];
    }
    final ConcurrentHashMap<String, AiHttpEngine.Call> httpCalls =
            new ConcurrentHashMap<String, AiHttpEngine.Call>();
    final ConcurrentHashMap<String, String> httpOpts =
            new ConcurrentHashMap<String, String>();
    final MainActivity.HttpGate httpGate = new MainActivity.HttpGate();
    /**
     * 重复 id 排队：同一 id 已有在途调用/请求时，后来的同 id
     * 调用不立即回调错误——那条回调会被 JS 当成第一个调用的
     * 结果（串话，第一个的真实结果随后被丢弃）。改为排队，
     * 前一个终结回调发出后再启动排队者，回调按序到达。
     * 每 id 最多排 8 个，超出丢弃并 toast 明示（不串话回调）。
     */
    final Object dupCallLock = new Object();
    final java.util.Map<String, java.util.ArrayDeque<Runnable>>
            dupCalls = new java.util.HashMap<String,
                    java.util.ArrayDeque<Runnable>>();
    final Object dupHttpLock = new Object();
    final java.util.Map<String, java.util.ArrayDeque<Runnable>>
            dupHttp = new java.util.HashMap<String,
                    java.util.ArrayDeque<Runnable>>();

    /** 调用方须持有 dupCallLock。启动一个排队的同 id 调用。 */
    void promoteDupCall(String id) {
        java.util.ArrayDeque<Runnable> q = dupCalls.get(id);
        if (q == null || q.isEmpty()) {
            dupCalls.remove(id);
            return;
        }
        Runnable next = q.poll();
        if (q.isEmpty()) dupCalls.remove(id);
        if (next != null) next.run();
    }

    /** 终结回调只发一次：认领成功才回调，重复终结直接丢弃。
     *  回调发出后启动排队的同 id 请求（保序）。 */
    void emitHttpTerminal(String id, Object token, String js) {
        synchronized (dupHttpLock) {
            if (!httpGate.claimFinish(id, token)) return;
            jsCallback(js);
            java.util.ArrayDeque<Runnable> q = dupHttp.get(id);
            if (q != null && !q.isEmpty()) {
                Runnable next = q.poll();
                if (q.isEmpty()) dupHttp.remove(id);
                if (next != null) next.run();
            } else {
                dupHttp.remove(id);
            }
        }
    }
    String aiStreamJs(String id, String type, int status,
                              String data) {
        return AiConfigController.aiStreamJs(id, type, status, data);
    }

    void jsCallback(final String js) {
        // 统一 FIFO 排队（见 queueJs）：保序 + 页面未就绪不丢
        host.queueJs(js);
    }

    // ---- 异步桥：工具后台线程执行，界面不卡死，可取消 ----
    // kind 区分调用来源："agent"=Agent 工具，"ui"=界面操作。
    // 停止 Agent 只取消 agent 类（cancelAgentCalls），不误伤界面调用；
    // 终端停止用 cancelCall(终端自己的 id)。旧三参 callAsync 按 ui 处理，
    // JS 侧 Agent 工具需改走四参 callAsync(id,method,args,"agent")。
    // 有界线程池（核心4/最大8/队列64，满时拒绝明示排队已满）
    final ExecutorService executor = MemoryGuard.newBoundedPool();
    // 闪退记录：在途操作计数 + 最近操作（心跳行引用，定位闪退时在干什么）
    final java.util.concurrent.atomic.AtomicInteger flightOps =
            new java.util.concurrent.atomic.AtomicInteger();
    volatile String flightLast = "-";
    int flightActiveOps() { return flightOps.get(); }
    String flightLastOp() { return flightLast; }
    String flightArgsSummary(JSONArray a) { return BridgeResultController.flightArgsSummary(a); }
    /** dex 索引单条目哈希缓存：同内容 dex 不重复读入/重建（v3.9.3）。 */
    final DexIndexCache<DexIndex> dexIndexCache =
            new DexIndexCache<DexIndex>();
    /** 启动期单飞锁（v5.0.1）：真机记录 listProjects 两次并行
     *  全量递归 dirSize（renderProjects 与恢复存档各调一次），
     *  堆临时冲到 235MB。JS 侧合并在途调用为主，Java 侧再串行
     *  兜底，任何重复调用都不并行遍历/枚举。 */
    final Object listProjectsLock = new Object();
    final Object listAppsLock = new Object();
    volatile java.util.List<String[]> appsCache;
    volatile long appsCacheAt;
    /** v4.4.27 重型只读串行锁：unified_search/dex_xref/dex_search/
     *  dex_index/method_detail/dex_context/search_workspace(_ex)/analyze 等
     *  重型工具同一时刻只跑一个（14:22 事故 unifiedSearch 与
     *  dexXref 并行把堆 142MB→511MB OOM）。前端同批只读仍并行
     *  发起，Java 侧在此排队；普通只读不进锁不受影响。可重入：
     *  analyze 内部调 dexIndex 同线程不死锁。 */
    final java.util.concurrent.locks.ReentrantLock heavyLock =
            new java.util.concurrent.locks.ReentrantLock(true);
    /** 重型工具入口内存守卫（v5.0.1）：高压先清 dex 索引缓存
     *  +GC 并落飞行记录；清后仍临界且属建索引类工具则明示
     *  拒绝不执行（smali_export 此前入口无守卫直接进重活）。
     *  analyze/search/dex_search 清后继续走逐文件守卫可部分
     *  结果。重入（同线程已持重型锁）不重复清缓存防清掉在用索引。 */
    String heavyGate(String what) {
        /* 重入（已持锁再进 withHeavyLock）不重复清缓存防清掉
         * 在用索引；首层持锁（holdCount==1）照常过守卫——
         * 守卫在锁内判，排队期间堆涨上来也能拦，不拿锁外
         * stale 判定放行，也不与在跑重型工具并发清缓存。 */
        if (heavyLock.getHoldCount() > 1) return null;
        long used = MemoryGuard.usedHeap();
        long max = MemoryGuard.maxHeap();
        if (!MemoryGuard.heapPressure(used, max)) return null;
        dexIndexCache.clear();
        Runtime.getRuntime().gc();
        long used2 = MemoryGuard.usedHeap();
        host.flightLog("MEM", "重型工具 " + what + " 高压降载: 清 dex "
                + "索引缓存+GC 堆 " + used + "->" + used2 + "/" + max);
        if (MemoryGuard.heavyMustRefuse(what, used2, max))
            return "ERROR: " + MemoryGuard.heavyRefuseMessage(
                    what, used2, max);
        return null;
    }
    String withHeavyLock(String what,
            java.util.concurrent.Callable<String> task) {
        try { heavyLock.lockInterruptibly(); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "ERROR: 已取消（等待重型工具串行锁时取消，未执行 "
                    + what + "）";
        }
        try {
            String gate = heavyGate(what);
            if (gate != null) return gate;
            return task.call(); }
        catch (Exception e) {
            return "ERROR: " + what + "失败: "
                    + e.getClass().getSimpleName()
                    + (e.getMessage() == null ? ""
                            : ": " + e.getMessage());
        } finally { heavyLock.unlock(); }
    }
    /** 内存压力降载：清 dex 索引缓存（租约中的等释放后 close）。 */
    public void trimMemory() { dexIndexCache.clear(); }
    /** OOM 兜底：释放 dex 缓存 + 诊断数字 + 裁剪快照提示，
     *  任务记录已落盘可重开恢复，不硬扛二次 OOM。 */
    String oomDiagnostic() {
        trimMemory();
        Runtime.getRuntime().gc();
        return "（OOM 兜底：已释放 dex 索引缓存，堆已用 "
                + MemoryGuard.usedHeap() + "/" + MemoryGuard.maxHeap()
                + "；请缩小分析范围/清理快照后重试，"
                + "中断任务重开 App 可恢复发送）";
    }
    /**
     * 统一 per-workspace 锁：打包/编辑/shell/合并/解包/快照回滚/
     * fileOp/manifestEdit/arsc/dex 替换全部同一把（可中断等待）。
     * 打包期间编辑/shell/合并改同一工作区会让产物与验证不一致，
     * 必须串行，不能各用各的锁。
     */
    final MainActivity.WsLocks wsLocks = new MainActivity.WsLocks();
    java.util.concurrent.locks.ReentrantLock wsLockFor(String dir) {
        String key;
        try { key = new File(dir == null ? "" : dir).getCanonicalPath(); }
        catch (Exception e) { key = String.valueOf(dir); }
        return wsLocks.lockFor(key);
    }

    /** path 所属工作区根（.opened/.orig_hashes 祖先、projects 子目录、
     *  或 active 快照工作区内），不在任何工作区返回 null。 */
    String wsRootForPath(String path) {
        if (path == null || path.isEmpty()) return null;
        try {
            File f = new File(path).getAbsoluteFile();
            File probe = f.isDirectory() ? f : f.getParentFile();
            while (probe != null) {
                if (new File(probe, ".opened").exists()
                        || new File(probe, ".orig_hashes").exists())
                    return probe.getCanonicalPath();
                probe = probe.getParentFile();
            }
            String projects = workspaceRoot().getCanonicalPath();
            String canon = f.getCanonicalPath();
            if (canon.startsWith(projects + File.separator)) {
                String rest = canon.substring(projects.length() + 1);
                int slash = rest.indexOf(File.separator);
                String first = slash < 0 ? rest : rest.substring(0, slash);
                if (!first.isEmpty()) return projects + File.separator + first;
            }
            Snapshot.Active a = activeSnap.current();
            if (!a.isEmpty() && insideActiveWs(a, path))
                return new File(a.ws).getCanonicalPath();
        } catch (Exception ignored) {}
        return null;
    }
    /** 取 path 所属工作区锁并 lockInterruptibly；无工作区返回 null。 */
    java.util.concurrent.locks.ReentrantLock lockWsForPath(String path)
            throws InterruptedException {
        String root = wsRootForPath(path);
        if (root == null) return null;
        java.util.concurrent.locks.ReentrantLock lock = wsLockFor(root);
        lock.lockInterruptibly();
        return lock;
    }
    java.util.concurrent.locks.ReentrantLock lockWs(String ws)
            throws InterruptedException {
        java.util.concurrent.locks.ReentrantLock lock = wsLockFor(ws);
        lock.lockInterruptibly();
        return lock;
    }
    /** active 快照登记（owner/代次令牌，见 Snapshot.ActiveRegistry）。 */
    final Snapshot.ActiveRegistry activeSnap =
            new Snapshot.ActiveRegistry();

    @JavascriptInterface
    public void setActiveSnapshot(String ws, String id) {
        // 手工登记不得覆盖 Agent 的 active（否则回滚设防被绕过、
        // Agent 改动捕获进错误快照）
        if (agentActiveAnyBlock("手工登记 active 快照") != null) return;
        activeSnap.set(ws, id, "");
    }
    // Agent 任务结束（成功/停止/失败）后 JS 按 (ws,id,owner) 清 active，
    // 否则后续界面改文件仍往旧快照捕获、clean 也一直跳过它；
    // 三者全对才清，旧任务收尾不误清新任务的 active。
    @JavascriptInterface
    public void clearActiveSnapshot() {
        // Agent 收尾须走 clearActiveSnapshotIf(ws,id,owner)；
        // 无条件清不得清掉 Agent 的 active
        if (agentActiveAnyBlock("手工清除 active 快照") != null) return;
        activeSnap.clearAll();
    }
    @JavascriptInterface
    public void clearActiveSnapshotIf(String ws, String id, String owner) {
        activeSnap.clearIf(ws, id, owner);
    }
    public String snapshotEnd(String ws, String id) {
        activeSnap.clearIfWsId(ws, id);
        return "OK";
    }
    public String snapshotEnd(String ws, String id, String owner) {
        activeSnap.clearIf(ws, id, owner);
        return "OK";
    }
    boolean insideActiveWs(Snapshot.Active a, String path) {
        if (a.isEmpty() || path == null) return false;
        try {
            String ws = new File(a.ws).getCanonicalPath();
            String p = new File(path).getCanonicalPath();
            return p.equals(ws) || p.startsWith(ws + File.separator);
        } catch (Exception e) { return false; }
    }
    // 改文件前捕获。无 active 快照或路径在工作区外时无事可做；
    // 捕获失败必须抛错让调用方放弃修改，绝不静默继续（假可回滚）。
    void captureChecked(String path) throws Exception {
        if (path == null) return;
        // active 中途换人（新任务登记）时对新快照重捕一遍，不把修改
        // 漏在新快照外；最多重捕 3 轮，仍在换人则抛错放弃修改。
        for (int round = 0; round < 3; round++) {
            Snapshot.Active a = activeSnap.current();
            if (a.isEmpty()) return;
            captureCheckedFor(a, path);
            Snapshot.Active now = activeSnap.current();
            if (now.gen == a.gen || now.isEmpty()) return;
        }
        throw new Exception("快照捕获失败，未做修改: active 快照连续切换 " + path);
    }
    /** 方案B strict：改包落盘点专用。无 active 快照时先自动建
     *  「改包前自动快照」再捕获（覆盖 MCP 直调/手动工具箱直调桥，
     *  不靠 JS 账本）；建快照失败或目标不在 active 工作区内直接
     *  抛错未落盘，绝不静默放行冒充可回滚。 */
    void captureCheckedStrict(String ws, String path)
            throws Exception {
        if (path == null) throw new Exception("改包目标为空，未落盘");
        Snapshot.Active a = activeSnap.current();
        if (a.isEmpty()) {
            if (ws == null || ws.isEmpty())
                throw new Exception("无 active 快照且无工作区，改包不可回滚，未落盘: " + path);
            String r = snapshotBegin(ws, "改包前自动快照（方案B）", "");
            String id = r == null ? "" : r.split("\n")[0].trim();
            if (id.isEmpty() || id.startsWith("ERROR")
                    || r.contains("[状态: failed]"))
                throw new Exception("无 active 快照，自动建快照失败，改包未落盘: "
                        + (r == null ? "" : r.replace("\n", " ").substring(0, Math.min(200, r.length()))));
            a = activeSnap.current();
            if (a.isEmpty() || !id.equals(a.id))
                throw new Exception("自动快照未生效（active 已切换），改包未落盘: " + path);
        }
        if (!insideActiveWs(a, path))
            throw new Exception("改包目标不在 active 快照工作区内，不可回滚，未落盘: "
                    + path + "（active 工作区 " + a.ws + "）");
        captureChecked(path);
        // 捕获后 active 若被清/换且新 active 不覆盖目标，视为未捕获
        Snapshot.Active now = activeSnap.current();
        if (!now.isEmpty() && now.gen != a.gen && !insideActiveWs(now, path))
            throw new Exception("快照捕获后 active 已切换且不覆盖目标，未落盘: " + path);
    }
    /** v9.0.12 统一事务守卫：目标在项目工作区内（非排除区）时，
     *  无 active 快照自动建快照再捕获、台账落盘，任一失败抛错
     *  未落盘（fail-closed），Agent/MCP/手动同口径。目标在工作区
     *  外或排除区返回 null（调用方明示不可回滚，不冒充）。
     *  返回台账令牌 ws\tid\top\tpath\tbeforeHash，写后 mutationDone。 */
    String mutationGuard(String op, String path) throws Exception {
        if (path == null) return null;
        String ws = WorkspaceMutation.workspaceOf(
                workspaceRoot().getAbsolutePath(), path);
        if (ws == null) {
            String root = wsRootForPath(path);
            if (root == null) return null;
            ws = root;
        }
        if (WorkspaceMutation.isExcluded(ws, path)) return null;
        // 父目录符号链接写穿：词法在区内、canonical 在区外拒绝
        File target = new File(path);
        if (!isSymlink(target)) {
            String canonWs = new File(ws).getCanonicalPath();
            String canon = target.getCanonicalPath();
            if (!canon.equals(canonWs)
                    && !canon.startsWith(canonWs + File.separator))
                throw new Exception("路径经符号链接指向工作区外，拒绝修改: " + path);
        }
        String before = WorkspaceMutation.sha256File(target);
        captureCheckedStrict(ws, path);
        Snapshot.Active a = activeSnap.current();
        String line = WorkspaceMutation.ledgerLine(a.id, a.owner, ws,
                op, path, before, "", System.currentTimeMillis(),
                "PREPARED", "");
        appendMutationLedger(ws, a.id, line);
        return ws + "\t" + a.id + "\t" + op + "\t" + path + "\t" + before;
    }
    void appendMutationLedger(String ws, String id, String line)
            throws Exception {
        File dir = new File(ws, ".snapshots/" + id);
        if (!dir.isDirectory() && !dir.mkdirs())
            throw new Exception("事务台账目录不可写，未落盘: " + dir);
        File f = new File(dir, "mutation-ledger.tsv");
        java.io.FileOutputStream fos =
                new java.io.FileOutputStream(f, true);
        try {
            fos.write(line.getBytes("UTF-8"));
            fos.getFD().sync();
        } finally { fos.close(); }
    }
    /** 写后登记台账 COMMITTED+afterHash；失败返回警告串（已落盘
     *  不假装台账完整），成功/无令牌返回空串。 */
    String mutationDone(String token) {
        if (token == null) return "";
        try {
            String[] p = token.split("\t", -1);
            String after = WorkspaceMutation.sha256File(new File(p[3]));
            Snapshot.Active a = activeSnap.current();
            appendMutationLedger(p[0], p[1],
                    WorkspaceMutation.ledgerLine(p[1],
                            a.isEmpty() ? "" : a.owner, p[0], p[2], p[3],
                            p[4], after, System.currentTimeMillis(),
                            "COMMITTED", ""));
            return "";
        } catch (Exception e) {
            // 9.0.14 登记失败尝试补 NEEDS_RECOVERY 行；结果降 partial
            // （JS parseResult/v9014ToolTier 认「登记失败」），不报 OK 成功
            try {
                String[] p = token.split("\t", -1);
                appendMutationLedger(p[0], p[1],
                        WorkspaceMutation.ledgerLine(p[1], "", p[0], p[2], p[3],
                                p[4], WorkspaceMutation.sha256File(new File(p[3])),
                                System.currentTimeMillis(), "NEEDS_RECOVERY",
                                "写后登记失败: " + e.getMessage()));
            } catch (Exception ignored) {}
            return "\n[事务台账] 写后登记失败（改动已落盘、快照可回滚，"
                    + "事务 NEEDS_RECOVERY 待核查）: " + e.getMessage();
        }
    }
    /** 工作区外覆盖写（如插件模板）：已有文件先备份 .bak-<时间>，
     *  备份失败抛错未覆盖。 */
    void backupExternalBeforeOverwrite(File f) throws Exception {
        if (f == null || !f.isFile()) return;
        File bak = new File(f.getParentFile(),
                f.getName() + ".bak-" + System.currentTimeMillis());
        java.nio.file.Files.copy(f.toPath(), bak.toPath());
        if (!bak.isFile() || bak.length() != f.length())
            throw new Exception("覆盖前备份失败，未落盘: " + f);
    }
    @JavascriptInterface
    public String activeSnapshotInfo() {
        Snapshot.Active a = activeSnap.current();
        if (a.isEmpty()) return "";
        return a.ws + "\t" + a.id + "\t" + (a.owner == null ? "" : a.owner);
    }
    void captureCheckedFor(Snapshot.Active a, String path)
            throws Exception {
        // 词法在工作区内、canonical 却在工作区外 = 经符号链接写穿：
        // 拒绝并回报，绝不静默改工作区外文件还假装可回滚。
        // 目标本身是链接时 canonical 指向目标，也按写穿拒绝（改链接本身请用 fileOp）。
        try {
            String wsLex = new File(a.ws).getAbsoluteFile()
                    .toPath().normalize().toString();
            String pLex = new File(path).getAbsoluteFile()
                    .toPath().normalize().toString();
            boolean lexInside = pLex.equals(wsLex)
                    || pLex.startsWith(wsLex + File.separator);
            if (lexInside && !pLex.equals(wsLex)
                    && java.nio.file.Files.isSymbolicLink(
                            new File(path).toPath())) {
                // 目标本身是链接：捕获链接本身，调用方一律原子替换/删除链接、
                // 不跟随写穿目标，回滚可恢复链接。
                Snapshot.captureBefore(new File(a.ws), a.id, new File(path));
                return;
            }
            if (lexInside && !insideActiveWs(a, path)) {
                throw new Exception("路径经符号链接指向工作区外，拒绝修改"
                        + "（写穿内容不在快照内）: " + path);
            }
        } catch (Exception e) {
            if (e.getMessage() != null
                    && e.getMessage().startsWith("路径经符号链接")) throw e;
            throw new Exception("快照捕获失败，未做修改: " + path
                    + "（" + e.getMessage() + "）");
        }
        if (!insideActiveWs(a, path)) return;
        try {
            Snapshot.captureBefore(new File(a.ws), a.id, new File(path));
        } catch (Exception e) {
            throw new Exception("快照捕获失败，未做修改: " + path
                    + "（" + e.getMessage() + "）");
        }
    }
    void capture(String path) {
        try { captureChecked(path); }
        catch (Exception e) { throw new RuntimeException(e.getMessage()); }
    }
    /**
     * 写操作回滚范围标注（P2-1）：在 active 快照工作区内且不在
     * 排除区返回空串（改动进入回滚范围）；否则返回明示标注，
     * 调用方拼到成功结果后，不让无快照/区外改动冒充可回滚。
     */
    String rollbackScopeNote(String path) {
        if (path == null) return "";
        Snapshot.Active a = activeSnap.current();
        if (a.isEmpty())
            return "\n[快照] 无 active 快照，当前改动不进入回滚范围"
                    + "（不可回滚）: " + path;
        if (!insideActiveWs(a, path))
            return "\n[快照] 路径在工作区外，不在本次回滚范围"
                    + "（不可回滚）: " + path;
        try {
            String ws = new File(a.ws).getCanonicalPath();
            String rel = new File(path).getCanonicalPath()
                    .substring(ws.length() + 1)
                    .replace(File.separatorChar, '/');
            if (Snapshot.isExcludedRel(rel))
                return "\n[快照] 路径在快照排除区，不在本次回滚范围"
                        + "（不可回滚）: " + path;
        } catch (Exception ignored) {}
        return "";
    }
    // shell 命令可能改工作区任意文件：执行前整区捕获一次。
    // 同一快照只需捕获一次——任务前文件已存旧内容，之后新增文件
    // 回滚时按 added 删除。捕获失败抛错，命令不执行。
    // 返回给用户看的说明（无 active 快照/已捕获过返回 null）。
    String captureWorkspaceForShell(File cwd) throws Exception {
        // v9.0.12：无 active 且 cwd 在工作区内时自动建快照整区捕获，
        // shell 改动不再无快照不可回滚；建失败抛错命令不执行。
        if (activeSnap.current().isEmpty() && cwd != null) {
            String ws = wsRootForPath(cwd.getAbsolutePath());
            if (ws != null) {
                String r = snapshotBegin(ws, "shell 前自动快照（v9.0.12）", "");
                String id = r == null ? "" : r.split("\n")[0].trim();
                if (id.isEmpty() || id.startsWith("ERROR")
                        || r.contains("[状态: failed]"))
                    throw new Exception("无 active 快照，自动建快照失败，shell 未执行");
            }
        }
        // active 中途换人则对新快照重捕；捕获的是旧快照时命令不得
        // 在新快照未捕获的情况下执行。
        for (int round = 0; round < 3; round++) {
            Snapshot.Active cur = activeSnap.current();
            String note = captureWorkspaceForShellOnce(cur);
            Snapshot.Active now = activeSnap.current();
            if (now.isEmpty() || activeSnap.isShellCaptured(now.gen))
                return note;
        }
        throw new Exception("快照捕获失败，shell 命令未执行: active 快照连续切换");
    }
    /** 沙箱专用：捕获必须绑定调用方拿锁时的 active，中途换人/被清
     *  直接抛错未执行，不捕获别的区冒充本区回滚设防。 */
    String captureWorkspaceForShellBound(Snapshot.Active a)
            throws Exception {
        Snapshot.Active now = activeSnap.current();
        if (now.isEmpty() || now.gen != a.gen
                || !now.ws.equals(a.ws) || !now.id.equals(a.id))
            throw new Exception("active 快照已切换，沙箱命令未执行");
        String note = captureWorkspaceForShellOnce(a);
        now = activeSnap.current();
        if (now.isEmpty() || now.gen != a.gen
                || !activeSnap.isShellCaptured(a.gen))
            throw new Exception("active 快照捕获期间已切换，沙箱命令未执行");
        return note;
    }
    String captureWorkspaceForShellOnce(Snapshot.Active a)
            throws Exception {
        if (a.isEmpty())
            return "[快照] 无 active 快照，当前改动不进入回滚范围"
                    + "（shell 改动不可回滚）";
        if (activeSnap.isShellCaptured(a.gen)) {
            // 已捕获过也显性标注范围+不可回滚统计，不只首条提示
            try {
                return "[快照] 本快照已整区捕获，shell 改动可回滚"
                        + "（排除区/区外/经链接写穿不可回滚）；"
                        + Snapshot.scopeOf(new File(a.ws), a.id)
                                .describe();
            } catch (Exception e) {
                return "[快照] 本快照已整区捕获，shell 改动可回滚"
                        + "（排除区 out/、.sandbox/、_splits/、.git/ "
                        + "与工作区外路径不可回滚）";
            }
        }
        File ws = new File(a.ws);
        try {
            Snapshot.captureBefore(ws, a.id, ws);
        } catch (Exception e) {
            throw new Exception("快照捕获失败，shell 命令未执行: "
                    + e.getMessage());
        }
        if (!activeSnap.markShellCaptured(a.gen)) return null;
        int unrecoverable = 0, links = 0;
        try {
            File cap = new File(ws, ".snapshots/" + a.id + "/captured.txt");
            if (cap.isFile()) {
                String t = new String(java.nio.file.Files.readAllBytes(
                        cap.toPath()), "UTF-8");
                for (String line : t.split("\n")) {
                    if (line.startsWith("X\t")) unrecoverable++;
                    else if (line.startsWith("L\t")) links++;
                }
            }
        } catch (Exception ignored) {}
        String scopeNote = "";
        try {
            scopeNote = "；" + Snapshot.scopeOf(ws, a.id).describe();
        } catch (Exception ignored) {}
        return "[快照] 执行前已捕获工作区，shell 改动可回滚"
                + "（排除区 out/、.sandbox/、_splits/、.git/、.orig_hashes、.opened "
                + "不在快照内，shell 改这些不可回滚；特殊文件同样不可回滚）"
                + (unrecoverable > 0
                    ? "（其中 " + unrecoverable + " 个文件在捕获前已被改动、不可回滚）"
                    : "")
                + (links > 0
                    ? "（工作区含 " + links + " 个符号链接：只记录链接本身，"
                      + "shell 经链接写穿到目标的内容不在快照内、不可回滚）"
                    : "")
                + scopeNote;
    }

    /**
     * 原子写文件：同目录临时文件写完+sync 后改名覆盖。rename 失败不退回
     * 直接写目标（截断原文件留半截），由 Packer.renameReplace 备份恢复。
     * 目标是符号链接时改名替换链接本身，不跟随写穿。取消在改名前检查：
     * 已取消则删临时文件、原文件不动（不落盘）。
     */
    void writeBytesAtomic(File target, byte[] data) throws Exception {
        File parent = target.getAbsoluteFile().getParentFile();
        if (parent != null && !parent.isDirectory()) parent.mkdirs();
        File tmp = new File(parent, target.getName() + ".tmp-"
                + System.nanoTime());
        try {
            FileOutputStream fos = new FileOutputStream(tmp);
            try {
                fos.write(data);
                fos.getFD().sync();
            } finally { fos.close(); }
            host.checkInterrupted();
            Packer.renameReplace(tmp, target);
        } catch (Exception e) {
            tmp.delete();
            throw e;
        }
    }
    boolean lexists(File f) { return WorkspaceController.lexists(f); }
    boolean isSymlink(File f) { return WorkspaceController.isSymlink(f); }
    /** 整份读入守卫：先按文件字节过 MemoryGuard.canHoldWhole
     *  （单份<=堆一半、读入后留 15% 余量），拒绝文案带已用堆/
     *  最大堆/文件字节；arsc/dex 整份路径统一走这里防 OOM。 */
    byte[] readGuardedFile(File f, String purpose)
            throws Exception {
        // 临界堆整份读入一律拒绝（v5.0.1）：canHoldWhole 只按
        // 文件字节算，492MB/512MB 时小 dex 也能过，但随后建
        // 索引的分配远大于文件本身，照样 OOM。先清缓存+GC 复查。
        if (MemoryGuard.heapPressure(MemoryGuard.usedHeap(),
                MemoryGuard.maxHeap())) {
            dexIndexCache.clear();
            Runtime.getRuntime().gc();
            if (MemoryGuard.heapCritical(MemoryGuard.usedHeap(),
                    MemoryGuard.maxHeap()))
                throw new java.io.IOException(
                        MemoryGuard.heavyRefuseMessage(purpose,
                                MemoryGuard.usedHeap(),
                                MemoryGuard.maxHeap()));
        }
        long len = f.length();
        if (!MemoryGuard.canHoldWhole(MemoryGuard.usedHeap(),
                MemoryGuard.maxHeap(), len))
            throw new java.io.IOException(MemoryGuard.refuseMessage(
                    purpose + " " + f.getName(), len));
        return java.nio.file.Files.readAllBytes(f.toPath());
    }

    /** zip 条目落盘：临时文件+改名，目标是链接时替换链接不写穿，取消不留半截。
     *  budget 按实际字节复核单条目/总量/压缩比，超限抛错删临时。 */
    void extractEntry(InputStream in, File out,
                              ZipGuard.Budget budget, String entryName)
            throws Exception {
        if (out.getParentFile() != null) out.getParentFile().mkdirs();
        File tmp = new File(out.getParentFile(),
                out.getName() + ".tmp-" + System.nanoTime());
        try {
            FileOutputStream fos = new FileOutputStream(tmp);
            try {
                byte[] buf = new byte[65536]; int n; long done = 0;
                while ((n = in.read(buf)) > 0) {
                    if (budget != null) budget.addBytes(entryName, n);
                    fos.write(buf, 0, n); done += n;
                    if (done % (8L * 1024 * 1024) < 65536)
                        host.checkInterrupted();
                }
            } finally { fos.close(); }
            host.checkInterrupted();
            Packer.renameReplace(tmp, out);
        } catch (Exception e) {
            tmp.delete();
            throw e;
        }
    }
    void extractEntry(InputStream in, File out) throws Exception {
        ZipGuard.Budget budget = new ZipGuard.Budget();
        budget.beginActual(-1);
        extractEntry(in, out, budget, out.getName());
    }

    /**
     * 终结一个调用并回调（只回调一次）：状态认领在 CallGate 锁内完成，
     * 谁先认领谁回调，另一方（取消/任务完成）看到条目已删直接放弃。
     * 所有登记集合随终结一并清理，不泄漏。
     */
    boolean finishCall(String id, String result) {
        synchronized (dupCallLock) {
            if (!host.callGate.claimFinish(id)) return false;
            emitBridgeCallback(id, result);
            promoteDupCall(id);
            return true;
        }
    }
    void emitBridgeCallback(String id, String result) {
        jsCallback("window.__bridgeCallback && window.__bridgeCallback("
                + JSONObject.quote(id) + ","
                + JSONObject.quote(trimBridgeResult(
                        result == null ? "" : result)) + ")");
    }
    /** 桥回调限长：纯文本可硬截断并明示；结构化 JSON 绝不切字符串
     *  （v4.4.20 切坏 JSON 致大文本/搜索/目录解析失败），须解析后
     *  按条目删减数组尾部、截长字符串字段，标 truncated 再序列化。 */
    String trimBridgeResult(String result) { return BridgeResultController.trimBridgeResult(result); }
    int trimJsonArray(JSONArray a) throws Exception { return BridgeResultController.trimJsonArray(a); }
    void trimJsonValue(Object v, int depth) throws Exception {
        BridgeResultController.trimJsonValue(v, depth);
    }

    @JavascriptInterface
    public void callAsync(String id, String method, String argsJson) {
        callAsync(id, method, argsJson, "ui");
    }

    @JavascriptInterface
    public void callAsync(final String id, final String method,
                          final String argsJson, final String kind) {
        callAsyncMode(id, method, argsJson, kind, "", "");
    }

    /**
     * 带任务工作模式的异步桥：前端 bridgeCall 对 Agent 任务传
     * run.workMode（pack/inject，任务启动时快照）与工作区路径，
     * dispatch 执行前过 InjectGuard，注入任务的改包类桥调用与
     * shell 写命令在 Java 侧也被拒并明示。手动 UI 调用不带模式
     * （workMode 空），不受注入拦截限制。启发式判定，非沙箱。
     */
    @JavascriptInterface
    public void callAsyncMode(final String id, final String method,
                          final String argsJson, final String kind,
                          final String workMode, final String ws) {
        final String k = "agent".equals(kind) ? "agent" : "ui";
        if (id == null || id.isEmpty()) return;
        java.util.concurrent.FutureTask<Void> ft =
                new java.util.concurrent.FutureTask<Void>(new Runnable() {
            public void run() {
                // 排队时已被取消认领终结：tryStart 失败，不执行、不回调（不复活）
                Thread.interrupted(); // 清掉线程池遗留的中断标志
                if (!host.callGate.tryStart(id)) return;
                host.currentCallId.set(id);
                host.currentCallKind.set(k);
                String result;
                try {
                    host.checkInterrupted();
                    JSONArray a = new JSONArray(argsJson == null ? "[]" : argsJson);
                    result = dispatch(method, a, workMode, ws);
                    // 非进程工具可能吞掉中断照常完成：已落盘的如实回报结果，
                    // 不假装"已取消什么都没发生"；未落盘的由各工具自己
                    // checkInterrupted/报告 PARTIAL。
                } catch (InterruptedException e) {
                    result = "ERROR: 已取消";
                } catch (Throwable e) {
                    // 必须捕获 Throwable：大 APK 建 dex 索引 OOM 是
                    // Error，只 catch Exception 会被 FutureTask 吞掉、
                    // 回调永远不来，任务只能等超时（v3.9.3 评审）。
                    String m = e.getMessage();
                    result = "ERROR: " + e.getClass().getSimpleName()
                            + (m == null || m.isEmpty() ? "" : ": " + m)
                            + (e instanceof OutOfMemoryError
                                ? oomDiagnostic()
                                : "");
                } finally {
                    host.currentCallId.remove();
                    host.currentCallKind.remove();
                    Thread.interrupted(); // 清中断标志，不污染线程池下一任务
                }
                // 先净化工具输出里伪造的标记，真标记只在下面追加一处
                result = host.sanitizeStopMarker(result);
                if (host.unconfirmedCallIds.remove(id) != null)
                    result = (result == null ? "" : result)
                            + "\n[[UNCONFIRMED_STOP]] 未确认停止：进程树终止未确认"
                            + "（可能仍有子进程），确认终止前不会开始下一任务";
                finishCall(id, result);
            }
        }, null);
        synchronized (dupCallLock) {
            if (!host.callGate.register(id, k, ft)) {
                // 重复 id：排队等前一个终结后再执行，不立即回调
                // 错误（会串话成第一个调用的结果）。
                java.util.ArrayDeque<Runnable> q = dupCalls.get(id);
                if (q == null) {
                    q = new java.util.ArrayDeque<Runnable>();
                    dupCalls.put(id, q);
                }
                if (q.size() >= 8) {
                    jsCallback("window.__toast && window.__toast("
                            + JSONObject.quote("重复调用 id 排队已满，"
                                    + "丢弃一个: " + id) + ")");
                    return;
                }
                q.add(new Runnable() {
                    public void run() {
                        callAsyncMode(id, method, argsJson, kind,
                                workMode, ws);
                    }
                });
                return;
            }
        }
        try {
            executor.execute(ft);
        } catch (java.util.concurrent.RejectedExecutionException e) {
            finishCall(id, "ERROR: 任务排队已满，请稍后重试"
                    + "（后台线程池上限 " + MemoryGuard.POOL_MAX_THREADS
                    + " 线程/排队 " + MemoryGuard.POOL_QUEUE_CAPACITY
                    + "，本次未执行）");
        } catch (Throwable e) {
            finishCall(id, "ERROR: 任务提交失败: "
                    + e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    @JavascriptInterface
    public void cancelCall(String id) {
        if (id == null) return;
        // 锁内复查状态并决胜：QUEUED 时原子认领终结（删状态），
        // Runnable 之后 tryStart 必失败，排队窗口取消后任务不得复活；
        // RUNNING 时只标记 cancelled，由 Runnable 自己终结回调。
        MainActivity.CallGate.CancelResult cr;
        synchronized (dupCallLock) {
            cr = host.callGate.cancel(id);
            if (cr.outcome == MainActivity.CallGate.CANCEL_QUEUED_CLAIMED) {
                // 已认领终结：取消 Future 后回调，再启动排队的
                // 同 id 调用（回调保序，不串话）。
                if (cr.future != null) cr.future.cancel(true);
                emitBridgeCallback(id, "ERROR: 已取消");
                promoteDupCall(id);
                return;
            }
        }
        if (cr.outcome == MainActivity.CallGate.CANCEL_NOT_FOUND) return;
        Process proc = host.runningProcs.get(id);
        if (proc != null) host.killProcessTree(proc);
        if (cr.future != null) cr.future.cancel(true);
        // 正在跑：中断+杀进程后由 Runnable 自己终结回调（只回一次），
        // 已输出/部分落盘由工具在结果里如实报告；进程树未确认终止时
        // 结果带 [[UNCONFIRMED_STOP]] 标记，JS 闸门不启动下一任务。
    }

    // 只取消 Agent 工具调用，不碰界面/终端调用
    @JavascriptInterface
    public void cancelAgentCalls() { cancelCallsByKind("agent"); }
    @JavascriptInterface
    public void cancelCallsByKind(String kind) {
        for (String id : host.callGate.idsByKind(kind)) cancelCall(id);
    }


    // ---- MCP 经中转站远程接入（v6.9.0，Eva 真机实测）----
    // 地址/令牌存 SharedPreferences MODE_PRIVATE，令牌不回传 JS 明文、
    // 不进条目/日志；信封 v2 HMAC 鉴权恒开，MCP 令牌必填。
    volatile McpRemoteRelay mcpRelay;
    volatile boolean mcpJsReady;
    final java.util.Map<String, String[]> mcpPending =
            new java.util.concurrent.ConcurrentHashMap<String, String[]>();
    final java.util.Map<String, Object> mcpPendingLocks =
            new java.util.concurrent.ConcurrentHashMap<String, Object>();

    abstract String dispatch(String m, JSONArray a, String workMode, String ws) throws Exception;
    // ---- 各职责层方法抽象声明（跨层调用， 实现在子类）----
    abstract android.content.SharedPreferences mcpRemotePrefs();
    public abstract void mcpRemoteJsReady();
    public abstract String mcpRemoteGet();
    public abstract String mcpRemoteSave(String baseUrl, String hubToken, String mcpToken, boolean clearHub, boolean clearMcp, boolean enabled, int pollSeconds);
    public abstract String mcpRemoteSetEnabled(boolean enabled);
    abstract void mcpRemoteAutoStart();
    abstract void mcpRemoteRestart();
    abstract String mcpRemoteDispatch(String messageJson) throws Exception;
    public abstract void mcpRemoteResult(String reqKey, String responseJson);
    abstract void shutdown();
    public abstract void httpCancel(String id);
    public abstract void httpOptions(String id, String optionsJson);
    public abstract void httpGet(String url, String headersJson, String id);
    public abstract String secretPut(String name, String value);
    public abstract String secretGet(String name);
    public abstract String taskExport(String id);
    public abstract String taskOp(String op, String argsJson) throws Exception;
    abstract SecretStore secrets();
    public abstract void httpPostStream(String url, String headersJson, String body, String id);
    abstract void startHttp(final String url, final String headersJson, final String body, final String id, final boolean stream);
    abstract void runHttp(String url, String headersJson, String body, final String id, final Object token, final boolean stream);
    public abstract void requestAllFiles();
    public abstract String storageInfo();
    public abstract void flightLogJs(String cat, String msg);
    public abstract String flightStatus();
    public abstract String flightExport();
    public abstract String diagnoseExport(String taskSummary);
    abstract String flightExportInternal(String taskSummary);
    abstract String flightLogcatTail();
    abstract void shareFlightFile(final File file, final String name, final String text);
    public abstract String flightClear();
    public abstract void pickApk();
    public abstract String rootCheck();
    public abstract String appIconInfo(String pkg);
    abstract java.util.List<String[]> appsRaw() throws Exception;
    abstract JSONObject appJson(String[] a) throws Exception;
    public abstract String listApps();
    public abstract String listAppsPage(String query, int offset, int limit);
    abstract String packerForEntry(String ln);
    public abstract String analyzeApk(final String path);
    abstract String analyzeApkLocked(String path);
    public abstract String analyzeWorkspace(final String ws);
    abstract String analyzeWorkspaceLocked(String ws);
    abstract File workspaceRoot();
    public abstract String openWorkspace(String apkPath, String pkg);
    public abstract String reopenWorkspace(String apkPath, String pkg);
    abstract String openWorkspaceInternal(String apkPath, String pkg, boolean force);
    abstract String openWorkspaceLocked(String apkPath, String pkg, boolean force);
    abstract void cleanupStaleStaging(String safePkg);
    abstract boolean isCompleteWs(File dir);
    abstract String backupTimestamp();
    abstract File uniqueChildDir(File parent, String base);
    abstract void moveItem(File src, File dst) throws Exception;
    abstract boolean mergePreserveInto(File bak, File dir) throws Exception;
    abstract String recoverReplaceBak(String safePkg, File dir) throws Exception;
    abstract String backupBeforeReplace(File dir, String safePkg) throws Exception;
    abstract void scanBackup(File dir, String prefix, java.util.Map<String, String> orig, java.util.Map<String, Long> sizes, java.util.Set<String> origDirs, java.util.List<String> rels, java.util.List<String> candDirs, java.util.List<String> unbacked, long[] total, boolean[] splitsSkipped) throws Exception;
    abstract java.util.List<String> extractZipTo(String apkPath, File staging) throws Exception;
    abstract void writeOrigHashes(File dir, java.util.List<String> rels) throws Exception;
    abstract String escapeHashRel(String rel);
    abstract String unescapeHashRel(String rel);
    abstract void collectHashes(File root, File dir, StringBuilder sb, java.util.Map<String, String> map) throws Exception;
    abstract void collectHashes(File root, File dir, StringBuilder sb) throws Exception;
    abstract String sha256(File f) throws Exception;
    abstract java.util.Map<String, String> origHashes(File dir);
    abstract java.util.Map<String, Long> origSizes(File dir);
    abstract Object[] origHashData(File dir);
    public abstract String openWorkspaceSplits(String apkPath, String pkg, String splitsJson, boolean force);
    abstract String openWorkspaceSplitsLocked(String apkPath, String pkg, String splitsJson, boolean force);
    abstract void recoverSplitBak(File ws);
    public abstract String reopenMerge(String apkPath, String pkg);
    abstract String reopenMergeLocked(String apkPath, String pkg);
    abstract boolean ensureParentDirs(File dir, String rel, java.util.Map<String, String> orig, java.util.Map<String, String> newHashes) throws Exception;
    abstract String sha256Cached(File f) throws Exception;
    public abstract String listDir(String path);
    public abstract String readFile(String path);
    public abstract String writeFile(String path, String content);
    abstract String writeFileLocked(String path, String content);
    abstract java.util.List<TextEdits.Edit> editsOf(String json) throws Exception;
    public abstract String previewEdits(String editsJson);
    public abstract String applyEdits(String ws, String editsJson, String expectedJson);
    public abstract String replaceText(String path, String expectedOld, String replacement, int expectedCount);
    public abstract String listProjects();
    abstract long dirSize(File d);
    abstract boolean manifestIndicatesSplit(File mfOrApk);
    abstract String[] installedSplits(String pkg);
    abstract String packInternal(String wsPath, String outputName, String newName, int newCode, String ksPath, String ksPass, String alias, String keyPass, boolean toStorageOutput);
    abstract String writeBuildLog(String ws, String result, long t0) throws Exception;
    abstract String packInternalLocked(String wsPath, String outputName, String newName, int newCode, String ksPath, String ksPass, String alias, String keyPass, boolean toStorageOutput);
    public abstract String packVersion(String wsPath, String oldName, String newName, int newCode);
    public abstract String packApk(String wsPath, String outputName, String newName, int newCode);
    public abstract String packApkOld(String wsPath, String outputName, String newName, int newCode);
    public abstract String logcat(String pkg, int lines);
    public abstract String deviceInfo();
    public abstract String runShell(String cmd, boolean root);
    public abstract String dexSearch(final String apkPath, final String keyword, final String mode);
    abstract String dexSearchLocked(String apkPath,String keyword,String mode);
    abstract String cleanSearchLine(String line);
    abstract boolean bytesContainNul(byte[] b);
    public abstract String searchWorkspace(final String ws, final String keyword);
    abstract String searchWorkspaceLocked(String ws,String keyword);
    abstract void searchDir(File dir,String kw,JSONArray hits,int[] binarySkipped)throws Exception;
    public abstract String fileOp(String op,String path,String arg);
    abstract String fileOpLocked(String op,String path,String arg);
    abstract void copyRec(File src,File dst)throws Exception;
    abstract boolean deleteRec(File f);
    abstract boolean deleteRecChecked(File f)throws Exception;
    public abstract String appAction(String action,String pkg,String path);
    public abstract String makePlugin(String name,String targetPkg,String cls,String method);
    abstract void writeText(File f,String t)throws Exception;
    abstract android.content.SharedPreferences pluginPrefs();
    abstract String readPluginPrefs();
    abstract boolean syncLocalPluginPrefs(String text);
    abstract String syncPluginChannels(String text,boolean fileOk);
    abstract boolean writePluginConfigVerified(String text);
    abstract String firstPersistPluginConfig()throws Exception;
    abstract String reconcilePluginChannels(String fileText) throws Exception;
    public abstract String lsposedScopeStatus(String pkg);
    public abstract String lsposedScopeRequest(String pkg);
    public abstract String lsposedPluginList();
    public abstract String lsposedPluginListEx();
    public abstract String lsposedPluginSyncRetry();
    public abstract String lsposedPluginSave(String text);
    public abstract String recorderGenerate(String eventsText);
    abstract File captureDir();
    abstract String captureReadText(File f);
    abstract java.util.List<CaptureBlock.Record> captureLoadRecords() throws Exception;
    abstract void captureSaveRecords( java.util.List<CaptureBlock.Record> records) throws Exception;
    abstract String captureInstalledVersion(String pkg);
    abstract boolean captureHasLibApp(String ws);
    abstract CaptureBlock.Evidence captureFindEvidence(String cls, String method, String signature);
    abstract boolean captureRemovePlugin(String pluginId) throws Exception;
    abstract String captureCleanArtifacts(CaptureBlock.Record rec, String keepPlan) throws Exception;
    abstract File capturesDir();
    abstract CaptureBlock.CaptureFileRef captureLoadCurrentRef();
    public abstract String captureImport(String text, String modeIgnored, String pkg, String ver);
    abstract String captureImportInternal(String text, String pkg, String ver, String sourceLabel);
    public abstract String captureQuery(String tool, String argsJson);
    public abstract String captureLocate(final String ws, final String host, final String pathsJson, final String pkg);
    public abstract String capturePlan(String payloadJson);
    public abstract String captureExecute(String payloadJson);
    public abstract String captureRecords();
    public abstract String captureRevoke(String recordId);
    public abstract String captureClearImport();
    abstract android.content.SharedPreferences captureServerPrefs();
    public abstract String captureServerGet();
    public abstract String captureServerSave(String baseUrl, String token, boolean clearToken);
    abstract HubHttpResult hubGet(String url, int maxBytes, String token) throws Exception;
    abstract void captureClearPending();
    public abstract String capturePull(String itemId, String mode, String pkg, String ver);
    public abstract String capturePullConfirm(boolean confirm);
    abstract File bundlesDir();
    abstract void bundleSaveRecords( java.util.List<BundleBlock.BundleRecord> records) throws Exception;
    abstract HubHttpResult hubPostBytes(String url, byte[] body, String token) throws Exception;
    public abstract String captureBundleTemplateGet();
    public abstract String captureBundleTemplateSave(String template, boolean reset);
    public abstract String captureBundleCreate(String taskType, String taskText, String notes);
    public abstract String captureBundleList();
    public abstract String captureBundleMarkDeleted(String itemId);
    public abstract String runShellTimeout(String cmd, boolean root, int sec);
    public abstract String runShellTimeout(String cmd, boolean root, int sec, String wsArg);
    abstract String runShellTimeoutLocked(String cmd, boolean root, int sec, File cwd);
    abstract boolean confirmSandboxTreeDead(Process p, boolean root, int pid, String markerWork);
    abstract boolean confirmSandboxMarkerDead(Process p, boolean root, int pid, String markerWork);
    abstract boolean confirmSandboxGroupDead(Process p, boolean root, int pid);
    public abstract String runShellSandboxed(String cmd, boolean root, int sec, boolean commit);
    public abstract String runShellSandboxed(String cmd, boolean root, int sec, boolean commit, String wsArg);
    abstract String runShellSandboxedLocked(final String cmd, final boolean root, int sec, boolean commit, Snapshot.Active a);
    public abstract String readFileRange(String path, long offset, int length);
    public abstract String readHex(String path, long offset, int length);
    public abstract String imageDataUrl(String path);
    abstract File wsManifest(String ws);
    abstract Verify.SystemManifest systemManifestOf(File apk);
    abstract Verify.SystemManifest systemParseManifestBytes( String ws, byte[] manifestBytes);
    abstract boolean isRefString(String s);
    abstract boolean versionNameIsRef(Axml.Info in);
    public abstract String manifestInfo(String ws);
    public abstract String manifestEdit(String ws, String json);
    abstract String manifestEditLocked(String ws, String json);
    public abstract String arscStrings(String ws, String keyword, int limit);
    public abstract String arscStrings(String ws, String keyword, int limit, int offset);
    public abstract String arscReplace(String ws, String oldS, String newS);
    abstract String arscReplaceLocked(String ws, String oldS, String newS);
    abstract java.util.List<File> wsDexFiles(String ws);
    abstract int dexOrdinal(String name);
    public abstract String dexReplace(String ws, String oldS, String newS);
    public abstract String dexReplaceForce(String ws, String oldS, String newS);
    public abstract String dexReplace(String ws, String oldS, String newS, boolean force);
    abstract String dexReplaceLocked(String ws, String oldS, String newS, boolean force);
    public abstract String dexContext(final String ws, final String className);
    abstract String dexContextLocked(String ws, String className);
    public abstract void pickImage();
    abstract android.graphics.Bitmap centerCropSquare(android.graphics.Bitmap bmp);
    abstract android.graphics.Bitmap iconBitmap(android.graphics.Bitmap square, int size, String kind);
    abstract boolean writeIconFile(File t, android.graphics.Bitmap bmp) throws Exception;
    abstract int densitySize(String dirName);
    public abstract String replaceIcon(String ws, String imagePath);
    abstract String replaceIconLocked(String ws, String imagePath);
    abstract String shellQuote(String s);
    abstract boolean isValidPkg(String pkg);
    abstract boolean containsPkgToken(String text, String pkg);
    abstract String parsePidFirstLine(String out);
    abstract String pidOf(String pkg);
    abstract String pidOf(String pkg, boolean allowProbe);
    abstract String crashSegment(String pkg);
    abstract String crashSegment(String pkg, long sinceMs);
    abstract String installErrorExplain(String out);
    public abstract void keepAlive(boolean on);
    abstract void requestKeepAlivePermissionsOnce();
    public abstract String installApk(String path, String pkg, boolean uninstallFirst);
    public abstract String installApk(String path, String pkg, boolean uninstallFirst, boolean secondProbe);
    abstract String installApkInner(String path, String pkg, boolean uninstallFirst, boolean secondProbe, String[] tmpHolder, Boolean smokeRequired);
    abstract String installViaSession(String apkPkg, java.util.List<File> localFiles, String rootFail, String notes);
    abstract String[] launchProbe(String pkg) throws Exception;
    abstract String[] secondProbe(String pkg, String pid, long startMs) throws Exception;
    abstract String installSuccessResult(String apkPkg, String msg, boolean secondProbe, java.io.File apkFile, Boolean smokeRequired);
    public abstract String evidenceDeviceQuery(String pkg);
    public abstract String launchApp(String pkg);
    public abstract void shareFile(String path);
    abstract void toastJs(String t);
    abstract String agentActiveBlock(String ws, String action);
    abstract String agentActiveAnyBlock(String action);
    public abstract String snapshotBegin(String ws, String label);
    public abstract String snapshotBegin(String ws, String label, String owner);
    public abstract String snapshotChanges(String ws, String id);
    public abstract String snapshotRollback(String ws, String id, String rel);
    public abstract String snapshotList(String ws);
    abstract File backupRoot();
    public abstract String backupCapture(String taskId, String txId, String path, String tool);
    public abstract String backupMark(String taskId, String txId, String path, String state);
    public abstract String backupList(String taskId);
    public abstract String backupRollback(String taskId, String txId);
    public abstract String backupKeep(String taskId, String txId, boolean keep);
    public abstract String backupCleanup();
    public abstract String backupStatus();
    public abstract String snapshotScope(String ws, String id);
    public abstract String snapshotClean(String ws, int keep);
    public abstract String snapshotCleanLimits(String ws, int maxCount, long maxTotalBytes, long maxAgeMillis);
    abstract String joinLines(java.util.List<String> l);
    public abstract String packApkEx(String wsPath, String outputName, String newName, int newCode, String ksPath, String ksPass, String alias, String keyPass);
    abstract DexIndexCache<DexIndex>.Lease dexIndexFor(String ws) throws Throwable;
    abstract String dexError(String what, Throwable e);
    public abstract String dexIndex(final String ws);
    abstract String dexIndexLocked(String ws);
    public abstract String unifiedSearch(final String ws, final String keyword, final int limit);
    abstract String unifiedSearchLocked(String ws, String keyword, int limit);
    public abstract String dexXref(final String ws, final String kind, final String query);
    public abstract String dexXref(final String ws, final String kind, final String query, final int limit);
    abstract String dexXrefLocked(String ws, String kind, String query, int limit);
    public abstract String methodDetail(final String ws, final String cls, final String method);
    abstract String methodDetailLocked(String ws, String cls, String method);
    public abstract String jadxDecompile(final String ws, final String cls, final String method, final String signature, final String dexName, final int offset, final int maxChars);
    abstract String jadxDecompileLocked(String ws, String cls, String method, String signature, String dexName, int offset, int maxChars);
    public abstract String dexkitQuery(final String ws, final String mode, final String paramsJson);
    abstract String dexkitQueryLocked(String ws, String mode, String paramsJson);
    abstract boolean isBenignDexMiss(String err);
    abstract File locateDexFor(String ws, String cls, String method, String signature, String dexName, StringBuilder reason, int[] duplicateCount) throws Throwable;
    public abstract String smaliExport(final String ws, final String cls, final String method, final String signature, final String dexName);
    abstract String smaliExportLocked(String ws, String cls, String method, String signature, String dexName);
    public abstract String smaliValidate(String text);
    public abstract String smaliPatch(String ws, String cls, String method, String signature, String smali, String dexName);
    public abstract String smaliPatch(String ws, String cls, String method, String signature, String smali, String dexName, String backend);
    abstract String smaliPatchLegacy(String ws, String cls, String method, String signature, String smali, String dexName);
    abstract String smaliPatchDexlib2(final String ws, final String cls, final String method, final String signature, final String smali, final String dexName);
    abstract String smaliPatchDexlib2Locked(String ws, String cls, String method, String signature, String smali, String dexName);
    public abstract String arscEntries(String ws, int limit);
    public abstract String arscEntries(String ws, int limit, int offset);
    public abstract String arscConsistency(String ws);
    public abstract String arscEntryEdit(String ws, String resIdText, String newValue);
    public abstract String arscReplaceAnyLength(String ws, String oldS, String newS);
    public abstract String compareApk(final String a, final String b);
    abstract void toolProgress(String text);
    abstract String stagedAnalysis(final String ws) throws Exception;
    public abstract String deepAnalysis(final String ws, final String mode, final String query, final String query2, final int limit);
    public abstract String workspaceStats(String ws);
    public abstract String buildHistory(String ws);
    public abstract String workbenchReport(String ws);
    public abstract String finalAcceptance(String ws);
    abstract boolean heavyAlive();
    public abstract String heavyIsolation(String ws, String argsJson);
    abstract void recordBuildHistory(String ws, String apkPath, String status, String signingMode);
    public abstract String screenshot(String ws);
    public abstract String testScript(String ws, String script);
    public abstract String crashAnalyze(String pkg);
    public abstract String resourceLookup(String ws, String query);
    public abstract String validateChanges(String ws);
    public abstract String aiMemoryRebuild(String ws);
    abstract String fileIndexJson(File root);
    abstract void collectFiles(File d, java.util.List<File> out, int cap);
    abstract String truncStr(String s, int max);
    abstract String jsonString(String s);
    public abstract String mergeSplits(String ws);
    abstract String mergeSplitsLocked(String ws);
    abstract String splitVersionProblem(String ws, java.util.List<File> splitDirs);
    abstract String finishMerge(String ws, File splits, SplitMerge.Result mr, String splitAttrNote, boolean splitAttrLeft);
    public abstract String searchWorkspaceEx(final String ws, final String keyword, final boolean regex, final String exts);
    abstract String searchWorkspaceExLocked(String ws, String keyword, boolean regex, String exts);
    abstract void searchDirEx(File dir, String kw, java.util.regex.Pattern pat, java.util.Set<String> extSet, JSONArray hits, int[] binarySkipped) throws Exception;
    abstract void flushLogBatch(int gen);
    abstract void appendLogLine(int gen, String line);
    public abstract void startLogTail(final String pkg);
    public abstract void stopLogTail();
    public abstract String renameProject(String path, String newName);
    abstract String renameProjectLocked(String path, String newName);
    public abstract String deleteProject(String path);
    abstract String deleteProjectLocked(String path);
    public abstract String perfInfo();
    public abstract void startVoice();
    public abstract void openBrowser(String url);
    abstract boolean personalBuild();
    public abstract boolean isPersonalBuild();
    public abstract String personalPrompt();
    abstract boolean updateHostOk(String host);
    abstract HttpURLConnection updateConn(String url) throws Exception;
    abstract String checkUpdate();
    abstract String certSha(PackageInfo pi) throws Exception;
    abstract long versionCodeOf(PackageInfo pi);
    abstract String downloadUpdate(String url, String name, long expectSize);
    abstract String installUpdate(String path);
    public abstract void httpPost(String url, String headersJson, String body, String id);
}
