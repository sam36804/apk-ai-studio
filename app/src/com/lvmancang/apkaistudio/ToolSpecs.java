package com.lvmancang.apkaistudio;
import java.util.*;
/** v4.0 工具单一规格（与 app/web/core.js TOOL_SPECS 同表，测试校验一致）。 */
final class ToolSpecs {
    static final class Spec { final String name,category; final boolean readOnly,confirm,injectBlocked; final int timeoutSec;
        Spec(String n,String c,boolean r,int t,boolean cf,boolean ib){name=n;category=c;readOnly=r;timeoutSec=t;confirm=cf;injectBlocked=ib;} }
    static final Map<String,Spec> ALL=new LinkedHashMap<String,Spec>();
    private static void put(String n,String c,boolean r,int t,boolean cf,boolean ib){ALL.put(n,new Spec(n,c,r,t,cf,ib));}
    static {
        put("todo_write", "agent", false, 60, false, false);
        put("project_memory_read", "agent", true, 60, false, false);
        put("project_memory_write", "agent", false, 60, false, false);
        put("list_dir", "apk", true, 60, false, false);
        put("read_file", "apk", true, 60, false, false);
        put("search_workspace", "apk", true, 120, false, false);
        put("dex_search", "apk", true, 120, false, false);
        put("write_file", "apk", false, 60, true, true);
        put("replace_text", "apk", false, 60, true, true);
        put("run_command", "shell", false, 60, true, false);
        put("grab_logcat", "android", true, 60, false, false);
        put("analyze", "apk", true, 300, false, false);
        put("pack_apk", "apk", false, 600, true, true);
        put("copy_file", "apk", false, 120, true, true);
        put("move_file", "apk", false, 120, true, true);
        put("delete_file", "apk", false, 120, true, true);
        put("manifest_info", "apk", true, 60, false, false);
        put("manifest_edit", "apk", false, 120, true, true);
        put("dex_replace_string", "apk", false, 300, true, true);
        put("arsc_strings", "apk", true, 120, false, false);
        put("arsc_replace_string", "apk", false, 120, true, true);
        put("read_hex", "apk", true, 60, false, false);
        put("install_apk", "android", false, 600, true, true);
        put("launch_app", "android", false, 120, false, false);
        put("force_stop", "android", false, 60, true, false);
        put("merge_splits", "apk", false, 300, true, true);
        put("task_plan", "agent", false, 60, false, false);
        put("task_step", "agent", false, 60, false, false);
        put("dex_index", "apk", true, 300, false, false);
        put("dex_xref", "apk", true, 300, false, false);
        put("method_detail", "apk", true, 300, false, false);
        put("compare_apk", "apk", true, 300, false, false);
        put("workspace_stats", "project", true, 120, false, false);
        put("build_history", "project", true, 60, false, false);
        put("screenshot", "android", false, 60, false, true);
        put("test_script", "android", false, 600, false, true);
        put("crash_analyze", "android", true, 60, false, false);
        put("resource_lookup", "apk", true, 120, false, false);
        put("validate_changes", "apk", true, 300, false, false);
        put("ai_memory_rebuild", "agent", false, 300, false, true);
        put("lsposed_plugin_list", "plugin", true, 60, false, false);
        put("lsposed_plugin_save", "plugin", false, 60, true, false);
        put("lsposed_probe_log", "plugin", true, 60, false, false);
    }
    static boolean injectBlocked(String n){Spec s=ALL.get(n);return s!=null&&s.injectBlocked;}
}
