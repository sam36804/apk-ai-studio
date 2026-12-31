package com.lvmancang.apkaistudio;

import org.json.JSONObject;

/** 插件生成纯逻辑（录制事件生成规则、脚本插件模板文本）。
 * 自 MainActivity.Bridge 逐字抽出，行为不变；Bridge 保留同名委托/调用。 */
final class PluginController {
    private PluginController() {}

    static String recorderGenerate(String eventsText){
        try{
            if(eventsText==null||eventsText.trim().isEmpty())
                return "ERROR: 录制事件为空，先在目标应用悬浮窗录制并点结束";
            if(eventsText.length()>300000)
                return "ERROR: 录制事件过大（"+eventsText.length()
                    +" 字），已拒绝未截断生成";
            RecordEngine.Recording rec=
                RecordEngine.decodeEvents(eventsText);
            if(rec.events.isEmpty())
                return "ERROR: 录制事件解析为空（格式不对或日志分片不齐），未生成";
            RecordEngine.RuleSet rs=RecordEngine.generate(
                rec.pkg,rec.versionCode,rec.events);
            JSONObject o=new JSONObject();
            o.put("pkg",rec.pkg);
            o.put("versionCode",rec.versionCode);
            o.put("events",rec.events.size());
            o.put("ruleSpec",RecordEngine.encodeRules(rs));
            o.put("summary",RecordEngine.summarize(rs));
            org.json.JSONArray steps=new org.json.JSONArray();
            for(RecordEngine.Step st:rs.steps){
                JSONObject so=new JSONObject();
                so.put("idx",st.idx);
                so.put("action",st.action);
                so.put("trigger",st.triggerActivity);
                so.put("selector",st.selector.idName.isEmpty()
                    ?st.selector.text:st.selector.idName);
                so.put("score",st.selector.score);
                so.put("confidence",st.selector.confidence());
                so.put("enabled",st.enabled);
                so.put("dynamic",st.dynamic);
                so.put("uniqueUnknown",st.selector.uniqueUnknown);
                so.put("success",st.success);
                so.put("hookHint",st.hookHint);
                steps.put(so);
            }
            o.put("steps",steps);
            return o.toString();
        }catch(Exception e){ return "ERROR: "+e.getMessage(); }
    }
    /** 脚本插件目录名净化（原 makePlugin 内联逻辑）。 */
    static String safePluginName(String name) {
        return name.replaceAll("[^A-Za-z0-9_\\u4e00-\\u9fff-]", "_");
    }

    /** 脚本插件 info.prop 文本（原 makePlugin 内联拼接）。 */
    static String pluginInfoText(String name, String targetPkg) {
        return "name=" + name + "\nauthor=APK AI 工坊\ntarget=" + targetPkg
                + "\nversion=1.0\n";
    }

    /** 脚本插件 main.java 骨架文本（原 makePlugin 内联拼接）。 */
    static String pluginMainText(String name, String targetPkg,
                                 String cls, String method) {
        return "// " + name + " 插件骨架（在宿主进程内运行，改完重启宿主生效）\n"
            + "// 目标包: " + targetPkg + "\n"
            + "log(\"" + name + " loaded\");\n"
            + "hook(\"" + cls + "\", \"" + method + "\", function(param){\n"
            + "    log(\"" + method + " called, args=\" + param.args);\n"
            + "    // param.setResult(...); // 需要改返回值时取消注释\n"
            + "    return param;\n"
            + "});\n";
    }
}
