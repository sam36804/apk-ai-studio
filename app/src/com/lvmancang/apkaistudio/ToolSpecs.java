package com.lvmancang.apkaistudio;
import java.util.*;
/** v4.0 工具单一规格（与 app/web/core.js TOOL_SPECS 同表，测试校验一致）。
 * run_command(v4.4.4)：默认 sandbox=true 走桥 runShellSandboxed（隔离副本
 * +commit），sandbox=false 显式直跑 runShellTimeout；规格行不变。 */
final class ToolSpecs {
    static final class Spec { final String name,category,group; final boolean readOnly,confirm,injectBlocked; final int timeoutSec;
        Spec(String n,String c,boolean r,int t,boolean cf,boolean ib,String g){name=n;category=c;readOnly=r;timeoutSec=t;confirm=cf;injectBlocked=ib;group=g;} }
    static final Map<String,Spec> ALL=new LinkedHashMap<String,Spec>();
    private static void put(String n,String c,boolean r,int t,boolean cf,boolean ib,String g){ALL.put(n,new Spec(n,c,r,t,cf,ib,g));}
    static {
        put("todo_write", "agent", false, 60, false, false, "agent");
        put("project_memory_read", "agent", true, 60, false, false, "agent");
        put("project_memory_write", "agent", false, 60, false, false, "agent");
        put("list_dir", "apk", true, 60, false, false, "files");
        put("read_file", "apk", true, 60, false, false, "files");
        put("search_workspace", "apk", true, 120, false, false, "analysis");
        put("dex_search", "apk", true, 120, false, false, "decompile");
        put("unified_search", "apk", true, 300, false, false, "decompile");
        put("write_file", "apk", false, 60, true, true, "files");
        put("replace_text", "apk", false, 60, true, true, "files");
        put("apply_edits", "apk", false, 120, true, true, "files");
        put("run_command", "shell", false, 60, true, false, "terminal");
        put("grab_logcat", "android", true, 60, false, false, "device");
        put("analyze", "apk", true, 300, false, false, "analysis");
        put("pack_apk", "apk", false, 600, true, true, "patch");
        put("copy_file", "apk", false, 120, true, true, "files");
        put("move_file", "apk", false, 120, true, true, "files");
        put("delete_file", "apk", false, 120, true, true, "files");
        put("manifest_info", "apk", true, 60, false, false, "analysis");
        put("manifest_edit", "apk", false, 120, true, true, "patch");
        put("dex_replace_string", "apk", false, 300, true, true, "patch");
        put("arsc_strings", "apk", true, 120, false, false, "analysis");
        put("arsc_replace_string", "apk", false, 120, true, true, "patch");
        put("read_hex", "apk", true, 60, false, false, "files");
        put("install_apk", "android", false, 600, true, true, "device");
        put("launch_app", "android", false, 120, false, false, "device");
        put("force_stop", "android", false, 60, true, false, "device");
        put("merge_splits", "apk", false, 300, true, true, "patch");
        put("task_plan", "agent", false, 60, false, false, "agent");
        put("task_step", "agent", false, 60, false, false, "agent");
        put("dex_index", "apk", true, 300, false, false, "analysis");
        put("dex_xref", "apk", true, 300, false, false, "decompile");
        put("method_detail", "apk", true, 300, false, false, "decompile");
        put("compare_apk", "apk", true, 300, false, false, "analysis");
        put("apk_deep_analysis", "apk", true, 300, false, false, "analysis");
        put("modify_acceptance", "apk", true, 60, false, false, "patch");
        put("workspace_stats", "project", true, 120, false, false, "analysis");
        put("build_history", "project", true, 60, false, false, "analysis");
        put("screenshot", "android", false, 60, false, true, "device");
        put("test_script", "android", false, 600, false, true, "device");
        put("crash_analyze", "android", true, 60, false, false, "analysis");
        put("resource_lookup", "apk", true, 120, false, false, "analysis");
        put("validate_changes", "apk", true, 300, false, false, "analysis");
        put("ai_memory_rebuild", "agent", false, 300, false, true, "agent");
        put("lsposed_plugin_list", "plugin", true, 60, false, false, "plugin");
        put("lsposed_plugin_save", "plugin", false, 60, true, false, "plugin");
        put("lsposed_probe_log", "plugin", true, 60, false, false, "plugin");
        put("recorder_import", "plugin", false, 60, true, false, "plugin");
        put("smali_export", "apk", true, 300, false, false, "decompile");
        put("smali_validate", "apk", true, 60, false, false, "decompile");
        put("smali_patch_method", "apk", false, 300, true, true, "patch");
        put("arsc_entries", "apk", true, 120, false, false, "analysis");
        put("arsc_entry_edit", "apk", false, 300, true, true, "patch");
        put("arsc_replace_any_length", "apk", false, 300, true, true, "patch");
        put("arsc_consistency", "apk", true, 120, false, false, "analysis");
        put("jadx_decompile", "apk", true, 300, false, false, "decompile");
        put("dexkit_query", "apk", true, 300, false, false, "decompile");
        put("ask_user", "agent", false, 1800, false, false, "agent");
        put("capture_stats", "capture", true, 60, false, false, "capture");
        put("capture_search", "capture", true, 60, false, false, "capture");
        put("capture_get", "capture", true, 60, false, false, "capture");
        put("capture_report", "capture", true, 60, false, false, "capture");
        put("hook_lifecycle", "plugin", true, 60, false, false, "plugin");
        put("workbench_report", "project", true, 120, false, false, "agent");
        put("final_acceptance", "project", true, 120, false, false, "agent");
        put("task_state", "agent", false, 60, false, false, "agent");
        put("heavy_isolation", "project", false, 120, false, false, "agent");
        put("smali_editor", "apk", false, 300, true, true, "patch");
        put("plugin_template", "plugin", false, 60, true, false, "plugin");
        put("hook_debug", "plugin", true, 60, false, false, "plugin");
    }
    static boolean injectBlocked(String n){Spec s=ALL.get(n);return s!=null&&s.injectBlocked;}
    /** v5.2.0 工具分组（与 core.js TOOL_GROUPS 同口径，全部默认开；
     * network 组只管 MCP 工具、无内置工具）。分组开关在前端
     * localStorage，关组工具不下发模型且执行前拦截；Java 侧只提供
     * 规格派生（groupOf/toolsInGroup），不另维护第二份名单。 */
    static final String[] GROUPS={"agent","files","analysis","decompile",
        "patch","terminal","device","plugin","capture","network"};
    static String groupOf(String n){
        if(n!=null&&n.startsWith("mcp__"))return "network";
        Spec s=ALL.get(n);return s==null?"":s.group;}
    static java.util.List<String> toolsInGroup(String g){
        java.util.List<String> out=new java.util.ArrayList<String>();
        for(Spec s:ALL.values())if(s.group.equals(g))out.add(s.name);
        return out;}

    /**
     * 工具 -> Java 桥方法名映射（注入拦截的单一来源）：injectBlocked=true
     * 的工具必须在此登记其全部桥方法，InjectGuard 从这里派生拦截表，
     * 不再手工维护第二份名单（v4.2.0 曾漏 smaliPatch/arscEntryEdit/
     * arscReplaceAnyLength 三个新写工具）。新增写工具时只改本表：
     * put(..., true) + 在此登记桥方法，漏登记会在类加载时直接抛错，
     * 不会静默放行。非工具的桥方法（快照回滚/打开工作区/更新等）
     * 由 InjectGuard 的 EXTRA_BLOCKED_METHODS 补充。
     */
    private static final Map<String,String[]> BRIDGE_METHODS=
            new LinkedHashMap<String,String[]>();
    private static void bridge(String tool,String... methods){
        BRIDGE_METHODS.put(tool,methods);
    }
    static {
        bridge("write_file","writeFile");
        bridge("replace_text","replaceText");
        bridge("apply_edits","applyEdits");
        bridge("pack_apk","packApk","packApkEx","packVersion");
        bridge("copy_file","fileOp");
        bridge("move_file","fileOp");
        bridge("delete_file","fileOp");
        bridge("manifest_edit","manifestEdit");
        bridge("dex_replace_string","dexReplace","dexReplaceForce");
        bridge("arsc_replace_string","arscReplace");
        bridge("install_apk","installApk");
        bridge("merge_splits","mergeSplits");
        bridge("screenshot","screenshot");
        bridge("test_script","testScript");
        bridge("ai_memory_rebuild","aiMemoryRebuild");
        bridge("smali_patch_method","smaliPatch");
        bridge("arsc_entry_edit","arscEntryEdit");
        bridge("arsc_replace_any_length","arscReplaceAnyLength");
        bridge("smali_editor","smaliPatch");
        for (Spec spec : ALL.values()) {
            if (spec.injectBlocked
                    && !BRIDGE_METHODS.containsKey(spec.name)) {
                throw new IllegalStateException(
                        "ToolSpecs: injectBlocked tool " + spec.name
                        + " has no bridge method mapping");
            }
        }
    }
    /** 全部 injectBlocked 工具对应的桥方法名集合（派生，不手写）。 */
    static Set<String> injectBlockedBridgeMethods(){
        Set<String> out=new HashSet<String>();
        for (Spec spec : ALL.values()) {
            if (!spec.injectBlocked) continue;
            String[] ms=BRIDGE_METHODS.get(spec.name);
            if (ms!=null) out.addAll(Arrays.asList(ms));
        }
        return out;
    }
    static boolean bridgeInjectBlocked(String method){
        return method!=null&&injectBlockedBridgeMethods().contains(method);
    }
}
