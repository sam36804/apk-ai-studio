package com.lvmancang.apkaistudio;

import android.webkit.JavascriptInterface;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** v9.1.3 阶段1：WebView JS Bridge 继承兼容反射检查（桌面 JVM）。
 * 遍历 Bridge 继承链 getMethods()（含继承与 javac 生成的 public
 * synthetic bridge 转发），验证 @JavascriptInterface 可发现、无签名
 * 重复、重载仅 callAsync、类型可 JS 转换、与 bridge_api_manifest.json
 * 清单零差异、代表类别覆盖、dispatch KNOWN 含 backup* 回归。
 * 真 WebView Instrumentation 需真机，本地 BLOCKED，不在此冒充。 */
public class V912BridgeCompatTest {
    static int pass;
    static void ok(boolean c, String m) {
        if (!c) throw new AssertionError(m);
        pass++; System.out.println("PASS [v912-bridge] " + m);
    }
    static String sig(Method m) {
        StringBuilder sb = new StringBuilder(m.getName()).append('(');
        Class<?>[] ps = m.getParameterTypes();
        for (int i = 0; i < ps.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(ps[i].getSimpleName());
        }
        return sb.append(')').toString();
    }
    public static void main(String[] a) throws Exception {
        // 继承链顺序与层数
        List<String> chain = new ArrayList<String>();
        for (Class<?> c = Bridge.class; c != null && c != Object.class;
             c = c.getSuperclass()) chain.add(c.getSimpleName());
        ok(chain.equals(Arrays.asList(
                "Bridge", "BridgeMiscUpdate", "BridgeAnalysis",
                "BridgeDexTools", "BridgeSnapshot", "BridgeInstall",
                "BridgeManifestDexEdit", "BridgeShellSandbox", "BridgeBundle",
                "BridgeCapture", "BridgePlugin", "BridgeSearchFiles",
                "BridgePack", "BridgeWorkspaceFiles", "BridgeWorkspaceOpen",
                "BridgeDevice", "BridgeMcpHttp", "BridgeCore")),
                "继承链 18 层顺序 " + chain.size());
        ok(Modifier.isPublic(Bridge.class.getModifiers()), "入口类 Bridge 为 public");

        // getMethods 全量：注解可发现（不只 getDeclaredMethods）
        Set<String> exposed = new TreeSet<String>();
        Map<String, Integer> byName = new HashMap<String, Integer>();
        Set<String> allowed = new HashSet<String>(Arrays.asList(
                "String", "boolean", "int", "long", "void"));
        int syntheticExposed = 0;
        for (Method m : Bridge.class.getMethods()) {
            if (m.getDeclaringClass() == Object.class) continue;
            if (!m.isAnnotationPresent(JavascriptInterface.class)) continue;
            String s = sig(m);
            ok(exposed.add(s), "签名不重复 " + s);
            Integer n = byName.get(m.getName());
            byName.put(m.getName(), n == null ? 1 : n + 1);
            ok(Modifier.isPublic(m.getModifiers()), "暴露方法 public " + s);
            ok(allowed.contains(m.getReturnType().getSimpleName()),
                    "返回类型可 JS 转换 " + s + " -> "
                    + m.getReturnType().getSimpleName());
            for (Class<?> p : m.getParameterTypes())
                ok(allowed.contains(p.getSimpleName()),
                        "参数类型可 JS 转换 " + s);
            if (m.isSynthetic()) syntheticExposed++;
            // 真实声明须在继承链某层且带注解（synthetic 转发不算声明）
            boolean declared = false;
            for (Class<?> c = Bridge.class; c != null && c != Object.class;
                 c = c.getSuperclass()) {
                try {
                    Method d = c.getDeclaredMethod(
                            m.getName(), m.getParameterTypes());
                    if (!d.isSynthetic()
                            && d.isAnnotationPresent(JavascriptInterface.class)
                            && Modifier.isPublic(d.getModifiers())) {
                        declared = true; break;
                    }
                } catch (NoSuchMethodException ignored) {}
            }
            ok(declared, "继承链真实声明带注解 " + s);
        }
        ok(exposed.size() == 139, "JS 暴露签名 139，实际 " + exposed.size());
        ok(byName.size() == 138, "JS 暴露唯一名 138，实际 " + byName.size());
        List<String> overloads = new ArrayList<String>();
        for (Map.Entry<String, Integer> e : byName.entrySet())
            if (e.getValue() > 1) overloads.add(e.getKey() + "x" + e.getValue());
        ok(overloads.equals(Arrays.asList("callAsyncx2")),
                "重名重载仅 callAsyncx2 " + overloads);
        ok(syntheticExposed == 0,
                "暴露方法无 synthetic bridge 转发（中间层已 public，"
                + "getMethods 直接发现真实声明），实际 " + syntheticExposed);
        for (Class<?> c = Bridge.class; c != null && c != Object.class;
             c = c.getSuperclass())
            ok(Modifier.isPublic(c.getModifiers()),
                    "继承链类 public " + c.getSimpleName());

        // 与清单零差异
        java.nio.file.Path manifestPath = Paths.get(
                "releases/9.1.4/bridge_api_manifest.json");
        if (!Files.exists(manifestPath))
            throw new AssertionError("FAIL 交付缺件: " + manifestPath
                    + " 不存在（重跑 tools/bridge_manifest.py 后随包交付）");
        if (!Files.exists(Paths.get("releases/9.1.3/bridge_api_manifest.json")))
            throw new AssertionError("FAIL 交付缺件: releases/9.1.3 清单未随包补齐");
        String manifest = new String(Files.readAllBytes(manifestPath), "UTF-8");
        Set<String> listed = new TreeSet<String>();
        Matcher mm = Pattern.compile("\"signature\":\\s*\"([^\"]+)\"")
                .matcher(manifest);
        while (mm.find()) listed.add(mm.group(1));
        ok(listed.equals(exposed), "清单与反射零差异 listed=" + listed.size()
                + " exposed=" + exposed.size());
        ok(manifest.contains("\"jsExposedSignatures\": 139"),
                "清单计数 139");
        ok(manifest.contains("\"strayAnnotations\": 0"),
                "无错位注解（confirmSandboxTreeDead 已移除）");

        // 代表类别覆盖
        String[][] reps = {
            {"应用信息", "listApps", "deviceInfo", "appIconInfo"},
            {"文件读写", "readFile", "writeFile", "readFileRange", "readHex"},
            {"工作区", "openWorkspace", "listDir", "searchWorkspace"},
            {"APK/DEX分析", "analyzeApk", "dexIndex", "manifestInfo",
             "compareApk"},
            {"抓包控制", "captureImport", "captureExecute", "captureQuery"},
            {"MCP/HTTP", "mcpRemoteGet", "httpGet", "httpPost"},
            {"任务取消/查询", "cancelCall", "cancelAgentCalls", "taskOp",
             "callAsync"},
            {"构建控制", "packApk", "packVersion", "installApk"},
        };
        for (String[] cat : reps)
            for (int i = 1; i < cat.length; i++)
                ok(byName.containsKey(cat[i]),
                        "代表类别 " + cat[0] + " 含 " + cat[i]);

        // dispatch 回归：backup* 曾漏登记 KNOWN 被未知方法拦截
        for (String n : new String[]{"backupCapture", "backupCleanup",
                "backupKeep", "backupList", "backupMark", "backupRollback",
                "backupStatus", "runShellSandboxed", "jadxDecompile"})
            ok(BridgeDispatch.isKnown(n), "dispatch KNOWN 含 " + n);
        ok(!BridgeDispatch.isKnown("deleteFile"),
                "dispatch KNOWN 不含 deleteFile（JS 须走 fileOp delete）");
        ok(!BridgeDispatch.isKnown("noSuchMethod912"),
                "未知方法仍拒绝");
        // dispatchOnly 方法不得被 JS 直达（无注解）
        for (String n : new String[]{"runShellSandboxed", "jadxDecompile",
                "deepAnalysis", "applyEdits", "trimMemory"})
            ok(!byName.containsKey(n), "dispatchOnly 不直达 JS " + n);
        System.out.println("V912_BRIDGE_PASS " + pass
                + " exposed=" + exposed.size() + " unique=" + byName.size());
    }
}
