package com.lvmancang.apkaistudio;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.Base64;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * 悬浮窗录制注入层（v5.1.0）：控制条挂目标 Activity decorView
 * （小控制区可点、其余区域不拦截触摸，不用系统悬浮窗权限），
 * 描边 Overlay 不吃触摸。录制 View 点击/Activity 跳转/触摸坐标，
 * 密码不录；ui_rule 按 RecordEngine 判定执行（影子只描边、
 * 命中多/零停、低置信停、指纹不一致降级，宁可停下不乱点）。
 * 所有回调先查门控（插件关掉后旧 Hook 不再录制/执行）。
 */
final class RecorderRuntime {
    interface Host {
        void log(String msg);
        boolean isCurrent(String pkg, PluginConfig.Plugin p);
        List<PluginConfig.Plugin> current(String pkg);
    }

    private static final String BAR_TAG = "apkstudio_recorder_bar";
    private static final String OUTLINE_TAG = "apkstudio_recorder_outline";
    private static final int MAX_SCAN_NODES = 800;
    private static final int MAX_SCAN_DEPTH = 24;
    private static final int MAX_POLLS = 20;

    private final Host host;
    private final Handler main = new Handler(Looper.getMainLooper());

    // 录制状态（单目标进程一份）
    private boolean recording = false;
    private boolean paused = false;
    private boolean executingRule = false;
    private long recordStartMs = 0;
    private String recordPkg = "";
    private final List<RecordEngine.Event> events =
            new ArrayList<RecordEngine.Event>();
    private RecordEngine.Event pendingTouch = null;
    private long pendingTouchAt = 0;
    // 规则执行状态：pluginId -> 下一个 click 步下标 / 健康度命中记录
    private final java.util.Map<String, Integer> clickPtr =
            new java.util.HashMap<String, Integer>();
    private final java.util.Map<String, List<Integer>> healthHits =
            new java.util.HashMap<String, List<Integer>>();
    private final java.util.Set<String> stopLogged =
            new java.util.HashSet<String>();
    // 正式执行失败步（performClick=false/异常）：停步不再重试，
    // 键含规则规格哈希，改规则后自动解禁（P1-3）
    private final java.util.Set<String> failedSteps =
            new java.util.HashSet<String>();

    RecorderRuntime(Host host) { this.host = host; }

    // ---------- Activity 生命周期 ----------
    void onActivityResume(final Activity act, final String pkg) {
        List<PluginConfig.Plugin> cur = host.current(pkg);
        if (cur == null || cur.isEmpty()) return;
        boolean hasRecorder = false, hasRule = false;
        for (PluginConfig.Plugin p : cur) {
            if (PluginConfig.TYPE_RECORDER.equals(p.type)) hasRecorder = true;
            if (PluginConfig.TYPE_UI_RULE.equals(p.type)) hasRule = true;
        }
        if (hasRecorder) {
            attachBar(act, pkg);
            if (recording && !paused && pkg.equals(recordPkg)) {
                RecordEngine.Event e = new RecordEngine.Event();
                e.kind = "activity";
                e.activity = act.getClass().getName();
                e.t = System.currentTimeMillis() - recordStartMs;
                addEvent(e);
                updateBar(act);
            }
        }
        if (hasRule) scheduleRuleScan(act, pkg, 0);
    }

    // ---------- 点击/触摸录制（HookEntry 回调） ----------
    void onViewClick(View v, String pkg) {
        if (!recording || paused || executingRule) return;
        if (!pkg.equals(recordPkg)) return;
        if (isOurView(v)) return;
        Activity act = activityOf(v);
        RecordEngine.Event e = eventOf(v, act);
        e.kind = "click";
        e.t = System.currentTimeMillis() - recordStartMs;
        pendingTouch = null; // 点击已命中控件，触摸兜底丢弃
        addEvent(e);
        if (act != null) { highlight(act, v, Color.rgb(0, 200, 120)); updateBar(act); }
    }

    void onTouch(Activity act, String pkg, MotionEvent ev) {
        if (!recording || paused || executingRule) return;
        if (!pkg.equals(recordPkg) || ev == null) return;
        if (ev.getActionMasked() != MotionEvent.ACTION_DOWN) return;
        // 控制条区域的触摸不录（按钮点击另走 performClick 且被 isOurView 滤）
        View bar = findTagged(act, BAR_TAG);
        if (bar != null) {
            int[] loc = new int[2];
            bar.getLocationOnScreen(loc);
            float x = ev.getRawX(), y = ev.getRawY();
            if (x >= loc[0] && x <= loc[0] + bar.getWidth()
                    && y >= loc[1] && y <= loc[1] + bar.getHeight()) return;
        }
        RecordEngine.Event e = new RecordEngine.Event();
        e.kind = "touch";
        e.activity = act.getClass().getName();
        e.x = (int) ev.getRawX();
        e.y = (int) ev.getRawY();
        e.flutter = RecordEngine.isFlutterSurface("", e.activity);
        e.t = System.currentTimeMillis() - recordStartMs;
        pendingTouch = e;
        pendingTouchAt = System.currentTimeMillis();
        final RecordEngine.Event pending = e;
        main.postDelayed(new Runnable() {
            @Override public void run() {
                // 600ms 内无 performClick 命中：自绘/Flutter 触摸兜底，
                // 低置信事件（生成步默认禁用须确认），不假装录到控件。
                if (pendingTouch == pending && recording && !paused) {
                    pendingTouch = null;
                    addEvent(pending);
                }
            }
        }, 600L);
    }

    private void addEvent(RecordEngine.Event e) {
        synchronized (events) {
            if (events.size() >= RecordEngine.MAX_EVENTS) return;
            events.add(RecordEngine.sanitize(e));
        }
    }

    private RecordEngine.Event eventOf(View v, Activity act) {
        RecordEngine.Event e = new RecordEngine.Event();
        e.activity = act == null ? "" : act.getClass().getName();
        e.cls = v.getClass().getName();
        try {
            if (v.getId() != View.NO_ID)
                e.idName = v.getResources().getResourceEntryName(v.getId());
        } catch (Throwable ignored) {}
        if (v instanceof TextView) {
            CharSequence t = ((TextView) v).getText();
            e.text = t == null ? "" : t.toString();
        }
        CharSequence d = v.getContentDescription();
        e.desc = d == null ? "" : d.toString();
        int inputType = v instanceof EditText
                ? ((EditText) v).getInputType() : InputType.TYPE_CLASS_TEXT;
        e.password = RecordEngine.isPasswordField(inputType, e.cls, e.idName);
        e.flutter = RecordEngine.isFlutterSurface(e.cls, e.activity);
        int[] loc = new int[2];
        try { v.getLocationOnScreen(loc); } catch (Throwable ignored) {}
        e.x = loc[0] + v.getWidth() / 2;
        e.y = loc[1] + v.getHeight() / 2;
        e.path = pathOf(v);
        e.container = containerOf(v);
        boolean[] trunc = new boolean[1];
        e.sameNameCount = countSame(act, e, trunc);
        e.sameNameUnknown = trunc[0]; // P1-5 扫描截断明示，不当唯一
        return RecordEngine.sanitize(e);
    }

    private String pathOf(View v) {
        List<String> parts = new ArrayList<String>();
        View cur = v;
        int depth = 0;
        while (cur != null && depth++ < 12) {
            String name = cur.getClass().getSimpleName();
            android.view.ViewParent parent = cur.getParent();
            int idx = parent instanceof ViewGroup
                    ? ((ViewGroup) parent).indexOfChild(cur) : 0;
            parts.add(0, name + "[" + idx + "]");
            cur = parent instanceof View ? (View) parent : null;
        }
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (sb.length() > 0) sb.append('/');
            sb.append(p);
        }
        return sb.toString();
    }

    /** 列表容器指纹：最近的 RecyclerView/ListView/ScrollView 祖先。 */
    private String containerOf(View v) {
        android.view.ViewParent p = v.getParent();
        int depth = 0;
        while (p instanceof View && depth++ < 12) {
            View pv = (View) p;
            String cls = pv.getClass().getName();
            String simple = pv.getClass().getSimpleName();
            if (simple.contains("RecyclerView") || simple.contains("ListView")
                    || simple.contains("GridView") || simple.contains("ScrollView")) {
                String id = "";
                try {
                    if (pv.getId() != View.NO_ID)
                        id = pv.getResources().getResourceEntryName(pv.getId());
                } catch (Throwable ignored) {}
                return cls + (id.isEmpty() ? "" : "/" + id);
            }
            p = pv.getParent();
        }
        return "";
    }

    private int countSame(Activity act, RecordEngine.Event e,
                          boolean[] truncatedOut) {
        if (act == null || act.getWindow() == null) {
            truncatedOut[0] = true; // 没扫成，唯一性未知
            return 1;
        }
        if (e.idName.isEmpty() && e.text.isEmpty() && e.desc.isEmpty())
            return 1;
        List<View> all = new ArrayList<View>();
        collect(act.getWindow().getDecorView(), 0, all, new int[1],
                truncatedOut);
        int n = 0;
        for (View v : all) {
            if (v.getVisibility() != View.VISIBLE) continue;
            String id = "", text = "", desc = "";
            try {
                if (v.getId() != View.NO_ID)
                    id = v.getResources().getResourceEntryName(v.getId());
            } catch (Throwable ignored) {}
            if (v instanceof TextView) {
                CharSequence t = ((TextView) v).getText();
                text = t == null ? "" : t.toString();
            }
            CharSequence d = v.getContentDescription();
            desc = d == null ? "" : d.toString();
            boolean same = (!e.idName.isEmpty() && e.idName.equals(id))
                    || (!e.text.isEmpty()
                        && e.text.equals(RecordEngine.cap(text, RecordEngine.TEXT_CAP)))
                    || (!e.desc.isEmpty()
                        && e.desc.equals(RecordEngine.cap(desc, RecordEngine.TEXT_CAP)));
            if (same) n++;
        }
        return Math.max(1, n);
    }

    // ---------- 悬浮控制条 ----------
    private void attachBar(final Activity act, final String pkg) {
        try {
            if (act.getWindow() == null) return;
            final ViewGroup decor = (ViewGroup) act.getWindow().getDecorView();
            if (findTagged(act, BAR_TAG) != null) { updateBar(act); return; }
            LinearLayout bar = new LinearLayout(act);
            bar.setTag(BAR_TAG);
            bar.setOrientation(LinearLayout.HORIZONTAL);
            bar.setBackgroundColor(Color.argb(220, 30, 30, 46));
            bar.setPadding(12, 8, 12, 8);
            final TextView count = new TextView(act);
            count.setTag("count");
            count.setTextColor(Color.WHITE);
            count.setText("录制 0");
            bar.addView(count);
            bar.addView(barButton(act, "开始", new View.OnClickListener() {
                @Override public void onClick(View v) { startRecord(act, pkg); }
            }));
            final Button pauseBtn = barButton(act, "暂停",
                    new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (!recording) { toast(act, "先点开始录制"); return; }
                    paused = !paused;
                    ((Button) v).setText(paused ? "继续" : "暂停");
                    toast(act, paused ? "已暂停（操作不记录）" : "继续录制");
                    updateBar(act);
                }
            });
            pauseBtn.setTag("pause");
            bar.addView(pauseBtn);
            bar.addView(barButton(act, "标记", new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (!recording || paused) { toast(act, "录制中才能标记"); return; }
                    RecordEngine.Event e = new RecordEngine.Event();
                    e.kind = "mark";
                    e.activity = act.getClass().getName();
                    e.t = System.currentTimeMillis() - recordStartMs;
                    addEvent(e);
                    toast(act, "已标记：上一个点击的广告本体将生成隐藏规则（关闭/跳过按钮生成自动点击）");
                    updateBar(act);
                }
            }));
            bar.addView(barButton(act, "结束", new View.OnClickListener() {
                @Override public void onClick(View v) { endRecord(act, pkg); }
            }));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT);
            lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            lp.topMargin = 90;
            decor.addView(bar, lp);
            makeDraggable(bar, lp);
            updateBar(act);
            host.log("[LSPilot] BRIDGE_OK recorder bar shown pkg=" + pkg
                    + " activity=" + act.getClass().getName());
        } catch (Throwable t) {
            host.log("[LSPilot] HOOK_FAIL recorder bar pkg=" + pkg
                    + " err=" + t);
        }
    }

    private Button barButton(Activity act, String text,
                             View.OnClickListener l) {
        Button b = new Button(act);
        b.setText(text);
        b.setTextSize(13);
        b.setOnClickListener(l);
        return b;
    }

    /** 长按拖动控制条（不挡正常点击）。 */
    private void makeDraggable(final View bar,
                               final FrameLayout.LayoutParams lp) {
        final float[] down = new float[2];
        final int[] startMargin = new int[2];
        final boolean[] dragging = new boolean[1];
        bar.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                dragging[0] = true;
                toast((Activity) v.getContext(), "拖动控制条，松手放下");
                return true;
            }
        });
        bar.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent ev) {
                if (!dragging[0]) return false;
                if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    down[0] = ev.getRawX(); down[1] = ev.getRawY();
                    startMargin[0] = lp.leftMargin; startMargin[1] = lp.topMargin;
                    return true;
                }
                if (ev.getActionMasked() == MotionEvent.ACTION_MOVE) {
                    lp.gravity = Gravity.TOP | Gravity.LEFT;
                    lp.leftMargin = startMargin[0]
                            + (int) (ev.getRawX() - down[0]);
                    lp.topMargin = Math.max(0, startMargin[1]
                            + (int) (ev.getRawY() - down[1]));
                    v.setLayoutParams(lp);
                    return true;
                }
                if (ev.getActionMasked() == MotionEvent.ACTION_UP
                        || ev.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                    dragging[0] = false;
                    return true;
                }
                return false;
            }
        });
    }

    private void updateBar(Activity act) {
        View bar = findTagged(act, BAR_TAG);
        if (bar == null) return;
        TextView count = (TextView) bar.findViewWithTag("count");
        if (count != null) {
            int n;
            synchronized (events) { n = events.size(); }
            count.setText(recording
                    ? (paused ? "已暂停 " : "录制中 ") + n
                    : "录制 " + n);
        }
    }

    private void startRecord(Activity act, String pkg) {
        synchronized (events) { events.clear(); }
        recording = true;
        paused = false;
        recordPkg = pkg;
        recordStartMs = System.currentTimeMillis();
        stopLogged.clear();
        RecordEngine.Event e = new RecordEngine.Event();
        e.kind = "activity";
        e.activity = act.getClass().getName();
        e.t = 0;
        addEvent(e);
        host.log("[LSPilot] BRIDGE_OK RECORDER_START pkg=" + pkg
                + " activity=" + e.activity);
        toast(act, "开始录制：关闭/跳过按钮直接点它；广告本体先点它再点标记隐藏，完点结束");
        updateBar(act);
    }

    private void endRecord(Activity act, String pkg) {
        if (!recording) { toast(act, "还没开始录制"); return; }
        recording = false;
        paused = false;
        List<RecordEngine.Event> snapshot;
        synchronized (events) {
            snapshot = new ArrayList<RecordEngine.Event>(events);
        }
        long vc = versionCode(act, pkg);
        String text = RecordEngine.encodeEvents(pkg, vc, snapshot);
        String crc = RecordEngine.crc32Hex(text);
        String session = Long.toString(System.currentTimeMillis(), 36);
        String b64 = Base64.encodeToString(
                text.getBytes(java.nio.charset.Charset.forName("UTF-8")),
                Base64.NO_WRAP);
        int chunk = 2500;
        int total = Math.max(1, (b64.length() + chunk - 1) / chunk);
        for (int i = 0; i < total; i++) {
            int from = i * chunk;
            int to = Math.min(b64.length(), from + chunk);
            host.log("[LSPilot] BRIDGE_OK RECORDER_EXPORT " + session
                    + " " + (i + 1) + "/" + total + " " + crc + " "
                    + b64.substring(from, to));
        }
        RecordEngine.RuleSet preview = RecordEngine.generate(pkg, vc, snapshot);
        host.log("[LSPilot] BRIDGE_OK RECORDER_DONE pkg=" + pkg
                + " events=" + snapshot.size() + " session=" + session
                + " preview=" + RecordEngine.summarize(preview));
        // 备份写目标外部文件目录（失败明示，不假报）
        try {
            File dir = act.getExternalFilesDir(null);
            if (dir != null) {
                File f = new File(dir, "apkstudio_recorder.txt");
                FileOutputStream out = new FileOutputStream(f);
                try { out.write(text.getBytes("UTF-8")); }
                finally { out.close(); }
                host.log("[LSPilot] BRIDGE_OK RECORDER_FILE " + f.getPath());
            }
        } catch (Throwable t) {
            host.log("[LSPilot] HOOK_FAIL recorder file backup err=" + t);
        }
        toast(act, "录制结束 " + snapshot.size()
                + " 条，回工坊插件中心点「导入录制」生成插件（影子试跑）");
        updateBar(act);
    }

    // ---------- ui_rule 执行 ----------
    private void scheduleRuleScan(final Activity act, final String pkg,
                                  final int poll) {
        main.postDelayed(new Runnable() {
            @Override public void run() {
                try {
                    if (act.isFinishing()) return;
                    boolean needMore = runRules(act, pkg);
                    if (needMore && poll < MAX_POLLS)
                        scheduleRuleScan(act, pkg, poll + 1);
                } catch (Throwable t) {
                    host.log("[LSPilot] HOOK_FAIL ui_rule scan pkg=" + pkg
                            + " err=" + t);
                }
            }
        }, poll == 0 ? 600L : 1500L);
    }

    /** 返回是否需要继续轮询（动态 hide/广告关闭未命中/点击步未完成）。 */
    private boolean runRules(Activity act, String pkg) {
        List<PluginConfig.Plugin> cur = host.current(pkg);
        if (cur == null) return false;
        boolean needMore = false;
        long currentVc = versionCode(act, pkg);
        for (PluginConfig.Plugin p : cur) {
            if (!PluginConfig.TYPE_UI_RULE.equals(p.type)) continue;
            if (!host.isCurrent(pkg, p)) continue;
            RecordEngine.RuleSet rs = RecordEngine.decodeRules(p.ruleSpec);
            if (rs.steps.isEmpty()) continue;
            // P1-2：影子/正式指针分开（键含模式+规格哈希），影子
            // 试跑推进不污染正式执行，改规则自动从头。
            String ptrKey = RecordEngine.ptrKey(p.id, rs.shadow, p.ruleSpec);
            // ptr=链内序号（非步 idx，动态步插队时 idx 不连续）
            int ptr = clickPtr.containsKey(ptrKey) ? clickPtr.get(ptrKey) : 0;
            int chainOrdinal = -1;
            boolean stopScan = false;
            for (RecordEngine.Step st : rs.steps) {
                if (stopScan) break;
                boolean isClick = "click".equals(st.action);
                // 动态步（hide/广告关闭 click）每轮扫描不进链指针；
                // 普通 click 链顺序执行，一轮只推进一步。
                boolean chainClick = isClick && !st.dynamic;
                int ordinal = chainClick ? ++chainOrdinal : -1;
                if (chainClick && ordinal < ptr) continue;
                if (chainClick && ordinal > ptr) break;
                String failKey = p.id + "|"
                        + RecordEngine.crc32Hex(p.ruleSpec) + "|" + st.idx;
                if (failedSteps.contains(failKey)) {
                    if (chainClick) break; // 失败步停步，链不再推进
                    continue;
                }
                if (!st.triggerActivity.isEmpty()
                        && !st.triggerActivity.equals(act.getClass().getName())) {
                    if (chainClick) needMore = true;
                    continue;
                }
                boolean[] truncated = new boolean[1];
                List<View> hits = findHits(act, st.selector, truncated);
                recordHealth(p.id, hits.size());
                RecordEngine.Verdict v = RecordEngine.verdict(
                        st, hits.size(), rs.shadow,
                        rs.versionCode, currentVc, truncated[0]);
                switch (v) {
                    case EXECUTE: {
                        boolean ok = execute(act, pkg, p, st, hits.get(0),
                                false, truncated[0]);
                        if (ok) {
                            if (chainClick)
                                clickPtr.put(ptrKey, ordinal + 1);
                            if (isClick && st.dynamic) {
                                // 广告关闭点击后界面将变，本轮扫描
                                // 结果已过期，停扫等下一轮重扫，
                                // 不拿旧控件树接着点链步。
                                needMore = true;
                                stopScan = true;
                            }
                        } else {
                            // P1-3：performClick=false 等失败记失败停步，
                            // 不推进指针、不报成功、不反复重试。
                            failedSteps.add(failKey);
                        }
                        break;
                    }
                    case SHADOW_ONLY: {
                        execute(act, pkg, p, st, hits.get(0), true,
                                truncated[0]);
                        if (chainClick) {
                            int next = ordinal + 1;
                            // P1-2：影子链走完重置指针，下一轮试跑
                            // 从头，不错位；正式指针不受影响。
                            if (RecordEngine.clickChainDone(rs.steps, next))
                                clickPtr.remove(ptrKey);
                            else clickPtr.put(ptrKey, next);
                        }
                        break;
                    }
                    case STOP_NONE:
                        needMore = true; // 还没出现，轮询等
                        if (truncated[0])
                            logStopOnce(pkg, p, st, v, hits.size(), true);
                        break;
                    default:
                        // STOP_MULTI/LOW/DISABLED/FINGERPRINT/TRUNCATED
                        logStopOnce(pkg, p, st, v, hits.size(), truncated[0]);
                        break;
                }
                if (chainClick) break; // 一轮只推进一步点击链
            }
        }
        return needMore;
    }

    /** 执行一步，返回是否真成功（P1-3：performClick 返回值不忽略，
     *  false/异常记 RECORDER_FAIL 返回 false，调用方停步不推进）。 */
    private boolean execute(Activity act, String pkg, PluginConfig.Plugin p,
                         RecordEngine.Step st, View target, boolean shadow,
                         boolean scanTruncated) {
        highlight(act, target, shadow
                ? Color.rgb(255, 170, 0) : Color.rgb(0, 200, 120));
        String sel = st.selector.idName.isEmpty()
                ? st.selector.text : st.selector.idName;
        if (shadow) {
            host.log("[LSPilot] BRIDGE_OK RECORDER_SHADOW plugin=" + p.name
                    + " step=" + st.idx + " action=" + st.action
                    + " selector=" + sel + " score=" + st.selector.score
                    + " pkg=" + pkg + "（影子试跑只描边未执行"
                    + (scanTruncated
                            ? "；扫描截断，唯一性未确认" : "") + "）");
            return true;
        }
        executingRule = true;
        try {
            boolean ok;
            if ("hide".equals(st.action)) {
                target.setVisibility(View.GONE);
                ok = target.getVisibility() == View.GONE;
            } else if ("click".equals(st.action)) {
                ok = target.performClick();
            } else {
                ok = false;
            }
            if (!ok) {
                host.log("[LSPilot] HOOK_FAIL RECORDER_FAIL plugin=" + p.name
                        + " step=" + st.idx + " action=" + st.action
                        + " selector=" + sel + " pkg=" + pkg
                        + "（performClick 返回 false 或隐藏未生效，"
                        + "记失败停步，未报成功）");
                return false;
            }
            host.log("[LSPilot] BRIDGE_OK RECORDER_EXEC plugin=" + p.name
                    + " step=" + st.idx + " action=" + st.action
                    + " selector=" + sel + " score=" + st.selector.score
                    + " health=" + healthOf(p.id) + " pkg=" + pkg);
            return true;
        } catch (Throwable t) {
            host.log("[LSPilot] HOOK_FAIL RECORDER_FAIL ui_rule exec plugin="
                    + p.name + " step=" + st.idx + " err=" + t
                    + " pkg=" + pkg + "（记失败停步）");
            return false;
        } finally {
            executingRule = false;
        }
    }

    private void logStopOnce(String pkg, PluginConfig.Plugin p,
                             RecordEngine.Step st,
                             RecordEngine.Verdict v, int hits,
                             boolean scanTruncated) {
        // 键含规格哈希：改规则后停步原因重新明示，不被旧日志吞掉
        String key = pkg + "|" + p.id + "|"
                + RecordEngine.crc32Hex(p.ruleSpec) + "|" + st.idx + "|" + v
                + "|" + (scanTruncated ? "trunc" : "");
        if (!stopLogged.add(key)) return;
        host.log("[LSPilot] BRIDGE_OK RECORDER_STOP plugin=" + p.name
                + " step=" + st.idx + " action=" + st.action
                + " verdict=" + v + " hits=" + hits
                + " score=" + st.selector.score + " pkg=" + pkg
                + (scanTruncated
                        ? "（控件树扫描封顶截断，唯一性未确认，不静默当唯一）"
                        : "（宁可停下不乱点）"));
    }

    private void recordHealth(String id, int hits) {
        List<Integer> list = healthHits.get(id);
        if (list == null) {
            list = new ArrayList<Integer>();
            healthHits.put(id, list);
        }
        list.add(Integer.valueOf(hits));
        while (list.size() > 20) list.remove(0);
    }

    private int healthOf(String id) {
        return RecordEngine.health(healthHits.get(id));
    }

    private List<View> findHits(Activity act, RecordEngine.Selector s,
                                boolean[] truncatedOut) {
        List<View> hits = new ArrayList<View>();
        if (act.getWindow() == null) {
            truncatedOut[0] = true; // 没扫成，唯一性未知
            return hits;
        }
        List<View> all = new ArrayList<View>();
        collect(act.getWindow().getDecorView(), 0, all, new int[1],
                truncatedOut);
        for (View v : all) {
            if (v.getVisibility() != View.VISIBLE) continue;
            String id = "", text = "", desc = "";
            try {
                if (v.getId() != View.NO_ID)
                    id = v.getResources().getResourceEntryName(v.getId());
            } catch (Throwable ignored) {}
            if (v instanceof TextView) {
                CharSequence t = ((TextView) v).getText();
                text = t == null ? "" : t.toString();
            }
            CharSequence d = v.getContentDescription();
            desc = d == null ? "" : d.toString();
            if (RecordEngine.matches(s, id, text, desc,
                    v.getClass().getName()))
                hits.add(v);
        }
        return hits;
    }

    /** 收集控件树；节点数/深度封顶截断时 truncatedOut[0]=true
     *  明示唯一性未确认（P1-5），不静默当扫全了。 */
    private void collect(View v, int depth, List<View> out, int[] seen,
                         boolean[] truncatedOut) {
        if (v == null) return;
        if (depth > MAX_SCAN_DEPTH) { truncatedOut[0] = true; return; }
        if (seen[0]++ >= MAX_SCAN_NODES) {
            truncatedOut[0] = true;
            return;
        }
        if (isOurView(v)) return;
        out.add(v);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++)
                collect(g.getChildAt(i), depth + 1, out, seen, truncatedOut);
        }
    }

    // ---------- 描边 ----------
    private void highlight(final Activity act, View target, final int color) {
        try {
            if (act.getWindow() == null) return;
            final ViewGroup decor = (ViewGroup) act.getWindow().getDecorView();
            int[] tLoc = new int[2], dLoc = new int[2];
            target.getLocationOnScreen(tLoc);
            decor.getLocationOnScreen(dLoc);
            View outline = new View(act) {
                @Override protected void onDraw(Canvas canvas) {
                    super.onDraw(canvas);
                    Paint paint = new Paint();
                    paint.setStyle(Paint.Style.STROKE);
                    paint.setStrokeWidth(6f);
                    paint.setColor(color);
                    canvas.drawRect(3, 3, getWidth() - 3, getHeight() - 3,
                            paint);
                }
            };
            outline.setTag(OUTLINE_TAG);
            outline.setClickable(false);
            outline.setFocusable(false);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    Math.max(10, target.getWidth()),
                    Math.max(10, target.getHeight()));
            lp.gravity = Gravity.TOP | Gravity.LEFT;
            lp.leftMargin = tLoc[0] - dLoc[0];
            lp.topMargin = tLoc[1] - dLoc[1];
            decor.addView(outline, lp);
            main.postDelayed(new Runnable() {
                @Override public void run() {
                    try { decor.removeView(outline); }
                    catch (Throwable ignored) {}
                }
            }, 700L);
        } catch (Throwable ignored) {}
    }

    // ---------- 工具 ----------
    private boolean isOurView(View v) {
        View cur = v;
        int depth = 0;
        while (cur != null && depth++ < 8) {
            Object tag = cur.getTag();
            if (BAR_TAG.equals(tag) || OUTLINE_TAG.equals(tag)) return true;
            android.view.ViewParent p = cur.getParent();
            cur = p instanceof View ? (View) p : null;
        }
        return false;
    }

    private View findTagged(Activity act, String tag) {
        if (act.getWindow() == null) return null;
        return act.getWindow().getDecorView().findViewWithTag(tag);
    }

    private Activity activityOf(View v) {
        Context ctx = v.getContext();
        int depth = 0;
        while (ctx instanceof ContextWrapper && depth++ < 8) {
            if (ctx instanceof Activity) return (Activity) ctx;
            ctx = ((ContextWrapper) ctx).getBaseContext();
        }
        return ctx instanceof Activity ? (Activity) ctx : null;
    }

    private long versionCode(Activity act, String pkg) {
        try {
            android.content.pm.PackageInfo info =
                    act.getPackageManager().getPackageInfo(pkg, 0);
            return android.os.Build.VERSION.SDK_INT >= 28
                    ? info.getLongVersionCode() : info.versionCode;
        } catch (Throwable t) {
            return -1;
        }
    }

    private void toast(Activity act, String text) {
        try {
            Toast.makeText(act.getApplicationContext(), text,
                    Toast.LENGTH_LONG).show();
        } catch (Throwable ignored) {}
    }
}
