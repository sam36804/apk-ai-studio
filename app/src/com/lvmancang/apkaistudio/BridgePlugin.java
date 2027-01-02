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
public abstract class BridgePlugin extends BridgeSearchFiles {
    BridgePlugin(MainActivity host) { super(host); }
    @JavascriptInterface
    public String makePlugin(String name,String targetPkg,String cls,String method){
        try{
            String safe=PluginController.safePluginName(name);
            File dir=new File(new File(host.storageRoot(),"plugins"),safe);
            dir.mkdirs();
            String info=PluginController.pluginInfoText(name,targetPkg);
String main=PluginController.pluginMainText(name,targetPkg,cls,method);
            backupExternalBeforeOverwrite(new File(dir,"info.prop"));
            backupExternalBeforeOverwrite(new File(dir,"main.java"));
            writeText(new File(dir,"info.prop"),info);
            writeText(new File(dir,"main.java"),main);
            return "OK\n"+dir.getAbsolutePath()+"\n含 info.prop 与 main.java，部署位置与 Hook API 以你用的模块框架文档为准。";
        }catch(Exception e){return "ERROR: "+e.getMessage();}
    }
    void writeText(File f,String t)throws Exception{
        writeBytesAtomic(f,t.getBytes("UTF-8"));
    }

    // ---- LSPosed 模块合一：插件管理（文件真相源 +
    // RemotePreferences 注入主通道 + 本地 prefs 镜像，
    // Provider 只读导出兜底）----
    // v3.9.1 根因修复：本地 prefs 此前用 MODE_WORLD_READABLE，
    // targetSdk>=24 时 getSharedPreferences 直接抛
    // SecurityException，同步恒失败、界面恒报 PARTIAL。
    // 现代 API 下本地 prefs 只作镜像，用 MODE_PRIVATE；
    // 注入主通道是 RemotePreferences，同步成败以它为准并
    // 明示 service 是否已连接（模块未启用时 service 不绑定）。
    android.content.SharedPreferences pluginPrefs(){
        return host.getSharedPreferences(PluginConfig.PREFS_NAME,
                android.content.Context.MODE_PRIVATE);
    }
    String readPluginPrefs(){
        try{
            android.content.SharedPreferences sp=pluginPrefs();
            if(!sp.contains(PluginConfig.PREFS_KEY))return null;
            return sp.getString(PluginConfig.PREFS_KEY,null);
        }catch(Exception e){ return null; }
    }
    /** 本地镜像写入+回读校验，重试 3 次。 */
    boolean syncLocalPluginPrefs(String text){
        for(int i=0;i<3;i++){
            try{
                android.content.SharedPreferences sp=pluginPrefs();
                if(sp.edit().putString(PluginConfig.PREFS_KEY,text)
                        .commit()
                        &&text.equals(sp.getString(
                                PluginConfig.PREFS_KEY,null)))
                    return true;
            }catch(Exception e){ /* 重试 */ }
            try{ Thread.sleep(80L*(i+1)); }
            catch(InterruptedException e){
                Thread.currentThread().interrupt(); return false;
            }
        }
        return false;
    }
    /** 最近一次同步状态（ListEx 透传前端明示）。 */
    /**
     * 同步到 RemotePreferences（主通道）+本地镜像，返回判定：
     * ok/file_only/partial/failed（见 PluginConfig.syncVerdict）。
     */
    String syncPluginChannels(String text,boolean fileOk){
        boolean connected=host.xposedService!=null;
        /* 文件落盘校验失败：绝不同步 remote/local，否则界面报未保存、
           目标进程却读到新配置实际生效（假失败）。 */
        boolean remoteOk=fileOk&&connected&&host.syncRemotePluginPrefs(text);
        boolean localOk=fileOk&&syncLocalPluginPrefs(text);
        String verdict=PluginConfig.syncVerdict(
                fileOk,connected,remoteOk,localOk);
        pluginSyncState=verdict;
        if("ok".equals(verdict))pluginSyncWarning="";
        else if("file_only".equals(verdict))
            pluginSyncWarning="配置已落盘到文件，但 LSPosed service "
                +"未连接（多半是模块总开关未启用）：RemotePreferences "
                +"主通道尚未同步，目标进程只能靠 Provider 兜底读文件，"
                +"可能读不到。请先在 LSPosed 启用「APK AI 工坊」模块，"
                +"再回插件中心点「重试同步」，然后重启目标看日志。";
        else if("partial".equals(verdict))
            pluginSyncWarning="配置已落盘到文件，但 RemotePreferences "
                +"同步失败（已重试 3 次并回读校验）：目标进程可能读旧"
                +"配置（已关闭插件可能复活/已打开可能不生效）。"
                +"请点「重试同步」，仍失败请重启手机后再试。";
        else
            pluginSyncWarning="插件配置落盘校验失败，未保存且未同步到 "
                +"RemotePreferences/本地镜像（目标进程不会读到这份新配置），请重试保存。";
        return verdict;
    }
    /** 写文件并回读校验（逐字一致才算落盘），失败重试一次。
     *  超 Provider 上限绝不落盘：读端会把过大文件视为损坏返回
     *  null，写进去等于把旧配置盖成不可读；直接判失败、旧文件
     *  保留（保存入口另在落盘前给明确 ERROR，见 lsposedPluginSave）。 */
    boolean writePluginConfigVerified(String text){
        try{
            if(text==null||text.getBytes("UTF-8").length
                    >PluginConfigProvider.MAX_CONFIG_BYTES)return false;
        }catch(Exception e){ return false; }
        try{ backupExternalBeforeOverwrite(
                PluginConfigProvider.configFile(host)); }
        catch(Exception e){ return false; }
        for(int i=0;i<2;i++){
            try{
                writeBytesAtomic(PluginConfigProvider.configFile(
                        host),text.getBytes("UTF-8"));
                String back=PluginConfigProvider.readConfigForHook(
                        host);
                if(text.equals(back))return true;
            }catch(Exception e){ /* 重试 */ }
        }
        return false;
    }
    /** 最近一次首次落盘是否真落盘（ListEx saved 真值用）。 */
    /**
     * 配置文件不存在时的首次落盘。先查 remote/local 非空配置：
     * 有则按序号取新者恢复写回文件再 reconcile 同步各通道，绝不
     * 落默认探针盖掉已有配置（文件被清/数据迁移后 remote/local
     * 还在时，默认探针会让已关插件复活、已配插件全丢）；三路皆无
     * （文件不存在且 remote/local 皆空）才落默认探针。文件存在但
     * 读不到/损坏（raw=null 且 isFile）返回 null 不覆盖。
     * reconcilePluginChannels 不回调用本方法、本方法不持锁，
     * 无递归/死锁；onServiceBind 后到只补同步 remote，不写文件，
     * 文件恢复统一走这里。
     */
    String firstPersistPluginConfig()throws Exception{
        java.io.File f=PluginConfigProvider.configFile(host);
        String raw=PluginConfigProvider.readConfigForHook(host);
        if(raw!=null||f.isFile())return null;
        String remote=host.readRemotePluginPrefs();
        String local=readPluginPrefs();
        String best=null;
        if(remote!=null&&!remote.trim().isEmpty())best=remote;
        if(local!=null&&!local.trim().isEmpty()
                &&(best==null||PluginConfig.seqOf(local)
                    >PluginConfig.seqOf(best)))
            best=local;
        if(best!=null){
            boolean fileOk=writePluginConfigVerified(best);
            pluginFirstPersistFileOk=fileOk;
            if(!fileOk){
                pluginSyncState="failed";
                long bytes=best.getBytes("UTF-8").length;
                pluginSyncWarning=bytes
                        >PluginConfigProvider.MAX_CONFIG_BYTES
                    ?"插件配置文件缺失，RemotePreferences/本地镜像里"
                        +"的旧配置过大（"+bytes+" 字节，超过上限 "
                        +PluginConfigProvider.MAX_CONFIG_BYTES
                        +" 字节），未写回文件、也未落默认探针覆盖；"
                        +"请删减插件后重新保存。"
                    :"插件配置文件缺失，已从 RemotePreferences/本地"
                        +"镜像读到旧配置，但写回文件校验失败，未落"
                        +"默认探针覆盖；请点「重试同步」或重新保存。";
                return best;
            }
            return reconcilePluginChannels(best);
        }
        long seq=PluginConfig.nextSeq(local,remote);
        String first=PluginConfig.withSeq(
                PluginConfig.defaultText(),seq);
        boolean fileOk=writePluginConfigVerified(first);
        pluginFirstPersistFileOk=fileOk;
        syncPluginChannels(first,fileOk);
        return first;
    }
    /** 打开列表时按序号修复各通道并返回生效文本。 */
    String reconcilePluginChannels(String fileText)
            throws Exception{
        if(fileText==null){pluginSyncState="unknown";
            pluginSyncWarning="";return null;}
        String remote=host.readRemotePluginPrefs();
        String local=readPluginPrefs();
        String best=fileText;
        if(remote!=null&&PluginConfig.seqOf(remote)
                >PluginConfig.seqOf(best))best=remote;
        if(local!=null&&PluginConfig.seqOf(local)
                >PluginConfig.seqOf(best))best=local;
        boolean fileOk=best.equals(fileText)
                ||writePluginConfigVerified(best);
        if(!fileOk){
            pluginSyncState="failed";
            pluginSyncWarning="插件配置序号较新的一份写回文件失败，"
                +"Provider 通道可能读旧配置，请点「重试同步」。";
            return best;
        }
        boolean connected=host.xposedService!=null;
        boolean remoteOk=best.equals(remote);
        boolean localOk=best.equals(local);
        if(remoteOk&&localOk){
            pluginSyncState=connected?"ok":"file_only";
            pluginSyncWarning=connected?""
                :"配置已落盘，但 LSPosed service 未连接（模块总开关"
                +"可能未启用）：RemotePreferences 主通道未确认，"
                +"请启用模块后点「重试同步」。";
        }else{
            syncPluginChannels(best,true);
        }
        return best;
    }
    /** 选定应用后查 LSPosed 作用域是否已勾选该包（libxposed
     *  service getScope 官方口径）。service 未连接=模块未启用/
     *  未勾工坊自身，checked=false 明示未知，不假报未勾选。 */
    @JavascriptInterface
    public String lsposedScopeStatus(String pkg){
        try{
            JSONObject o=new JSONObject();
            String p=pkg==null?"":pkg.trim();
            o.put("pkg",p);
            if(!isValidPkg(p)){o.put("connected",false);
                o.put("checked",false);o.put("state","unknown");
                o.put("error","包名不合法");
                return o.toString();}
            XposedService svc=host.xposedService;
            if(svc==null){o.put("connected",false);
                o.put("checked",false);o.put("state","disconnected");
                o.put("error","LSPosed service 未连接（模块未启用）");
                return o.toString();}
            java.util.List<String> scope=svc.getScope();
            if(scope==null){o.put("connected",true);
                o.put("checked",false);o.put("state","unknown");
                o.put("error","getScope 返回 null");
                return o.toString();}
            o.put("connected",true);
            boolean checked=scope.contains(p);
            o.put("checked",checked);
            o.put("state",checked?"checked":"unchecked");
            o.put("scopeSize",scope.size());
            return o.toString();
        }catch(Throwable t){
            return "{\"connected\":false,\"checked\":false,\"state\":\"unknown\","
                +"\"error\":"+JSONObject.quote(
                    String.valueOf(t.getMessage()))+"}";
        }
    }
    /** 一键勾选：libxposed requestScope 弹框架确认框，用户在
     *  LSPosed 确认后回调经 queueJs 通知前端复查；受理不等于
     *  已勾选，不假成功。 */
    @JavascriptInterface
    public String lsposedScopeRequest(String pkg){
        try{
            final String p=pkg==null?"":pkg.trim();
            if(!isValidPkg(p))return "ERROR: 包名不合法: "+p;
            XposedService svc=host.xposedService;
            if(svc==null)return "ERROR: LSPosed service 未连接"
                +"（先在 LSPosed 启用「APK AI 工坊」模块再勾选）";
            java.util.List<String> cur=svc.getScope();
            if(cur!=null&&cur.contains(p))
                return "OK 已勾选 "+p+"（作用域已包含，无需重复）";
            svc.requestScope(java.util.Collections.singletonList(p),
                new XposedService.OnScopeEventListener(){
                    public void onScopeRequestApproved(
                            java.util.List<String> approved){
                        boolean ok=approved!=null&&approved.contains(p);
                        String why=ok?"":"批准列表不含 "+p;
                        if(ok){try{
                            XposedService s2=host.xposedService;
                            java.util.List<String> sc=
                                s2==null?null:s2.getScope();
                            ok=sc!=null&&sc.contains(p);
                            if(!ok)why="批准后 getScope 复查未含 "+p;
                        }catch(Throwable t){ok=false;
                            why="批准后复查失败: "+t.getMessage();}}
                        host.queueJs("window.__lspScopeEvent&&"
                            +"__lspScopeEvent("+(ok?"true":"false")+","
                            +JSONObject.quote(p)+","
                            +JSONObject.quote(why)+")");
                    }
                    public void onScopeRequestFailed(String msg){
                        host.queueJs("window.__lspScopeEvent&&"
                            +"__lspScopeEvent(false,"
                            +JSONObject.quote(p)+","
                            +JSONObject.quote(
                                msg==null?"":msg)+")");
                    }
                });
            return "OK 已向 LSPosed 请求勾选 "+p
                +"，请在弹出的框架确认框里确认（确认后自动复查）";
        }catch(Throwable t){
            return "ERROR: 请求勾选失败: "+t.getMessage();
        }
    }
    @JavascriptInterface
    public String lsposedPluginList(){
        try{
            String first=firstPersistPluginConfig();
            if(first!=null)return first;
            return reconcilePluginChannels(
                    PluginConfigProvider.readConfig(host));
        }
        catch(Exception e){ return "ERROR: "+e.getMessage(); }
    }
    /** 带 saved+同步状态的插件列表 JSON。 */
    @JavascriptInterface
    public String lsposedPluginListEx(){
        try{
            boolean saved=PluginConfigProvider.hasSavedConfig(
                    host);
            String text;
            if(saved){
                text=reconcilePluginChannels(
                    PluginConfigProvider.readConfig(host));
            }else{
                text=firstPersistPluginConfig();
                if(text==null){
                    text=reconcilePluginChannels(
                        PluginConfigProvider.readConfig(host));
                    saved=PluginConfigProvider.hasSavedConfig(
                            host);
                }else{
                    /* 首次落盘失败不报 saved=true（假 verified） */
                    saved=pluginFirstPersistFileOk;
                }
            }
            JSONObject o=new JSONObject();
            o.put("saved",saved);
            o.put("text",text);
            o.put("warning",pluginSyncWarning);
            o.put("syncState",pluginSyncState);
            o.put("serviceConnected",host.xposedService!=null);
            o.put("fileSeq",PluginConfig.seqOf(
                    PluginConfigProvider.readConfigForHook(
                            host)));
            o.put("remoteSeq",PluginConfig.seqOf(
                    host.readRemotePluginPrefs()));
            o.put("localSeq",PluginConfig.seqOf(readPluginPrefs()));
            return o.toString();
        }
        catch(Exception e){ return "ERROR: "+e.getMessage(); }
    }
    /** 手动重试同步：重新同步各通道并回读校验。 */
    @JavascriptInterface
    public String lsposedPluginSyncRetry(){
        try{
            /* 从未保存时重试同步不得把默认探针真落盘启用 */
            if(!PluginConfigProvider.hasSavedConfig(host))
                return "ERROR: 还没有插件配置，先新建/保存一次插件"
                    +"（重试同步不会落盘默认探针）";
            String raw=PluginConfigProvider.readConfigForHook(
                    host);
            if(raw==null)
                return "ERROR: 插件配置文件读不到/已损坏，未同步、未落盘默认探针";
            String text=reconcilePluginChannels(raw);
            if(text==null)
                return "ERROR: 还没有插件配置，先新建/保存一次插件";
            boolean fileOk=writePluginConfigVerified(text);
            String verdict=syncPluginChannels(text,fileOk);
            if("ok".equals(verdict))
                return "OK 同步成功：配置已写入 RemotePreferences "
                    +"并回读校验一致（seq="+PluginConfig.seqOf(text)
                    +"）。重启目标应用后看 BRIDGE_OK/屏幕提示确认注入。";
            if("file_only".equals(verdict)
                    ||"partial".equals(verdict))
                return "PARTIAL "+pluginSyncWarning;
            return "ERROR: "+pluginSyncWarning;
        }catch(Exception e){ return "ERROR: "+e.getMessage(); }
    }
    @JavascriptInterface
    public String lsposedPluginSave(String text){
        try{
            java.util.List<PluginConfig.Plugin> list=PluginConfig.parse(text);
            for(PluginConfig.Plugin pl:list){
                if(!pl.target.isEmpty()&&!isValidPkg(pl.target))
                    return "ERROR: 目标包名不合法: "+pl.target;
                if(PluginConfig.TYPE_UI_RULE.equals(pl.type)){
                    if(pl.ruleSpec==null||pl.ruleSpec.trim().isEmpty())
                        return "ERROR: ui_rule 插件缺 rule_spec（录制生成或导入后保存），未保存";
                    if(pl.ruleSpec.length()>60000)
                        return "ERROR: rule_spec 超过 60000 字，已拒绝未截断保存";
                    if(RecordEngine.decodeRules(pl.ruleSpec).steps.isEmpty())
                        return "ERROR: ui_rule rule_spec 解析不出步骤，未保存（格式见录制导入）";
                }
                if(PluginConfig.TYPE_RECORDER.equals(pl.type)
                        &&pl.target.isEmpty())
                    return "ERROR: recorder 悬浮窗录制必须填目标包名（不录所有作用域），未保存";
            }
            long seq=Math.max(PluginConfig.nextSeq(
                    PluginConfigProvider.readConfigForHook(
                            host),
                    readPluginPrefs()),
                    PluginConfig.seqOf(host.readRemotePluginPrefs())+1);
            String serialized=PluginConfig.withSeq(
                    PluginConfig.serialize(list),seq);
            /* 落盘前按 UTF-8 字节预检 Provider 上限：超限直接
               拒绝、不写文件不同步，旧配置保留（写进去读端会
               把过大文件视为损坏，等于把旧配置盖成不可读）。 */
            long serializedBytes=serialized.getBytes("UTF-8").length;
            if(serializedBytes>PluginConfigProvider.MAX_CONFIG_BYTES)
                return "ERROR: 插件配置过大（"+serializedBytes
                    +" 字节，超过上限 "
                    +PluginConfigProvider.MAX_CONFIG_BYTES
                    +" 字节），未保存、未同步，旧配置保留；"
                    +"请删减插件或缩短名称/文字后重试。";
            boolean fileOk=writePluginConfigVerified(serialized);
            String verdict=syncPluginChannels(serialized,fileOk);
            if("failed".equals(verdict))
                return "ERROR: 插件配置落盘校验失败，未保存，"
                    +"请重试（旧配置未被宣称覆盖）。";
            if("partial".equals(verdict)||"file_only".equals(verdict))
                return "PARTIAL 已保存 "+list.size()+" 个插件到文件"
                    +"（seq="+seq+"，落盘回读校验通过），但 "
                    +pluginSyncWarning;
            return "OK 已保存 "+list.size()+" 个插件（seq="+seq
                +"，RemotePreferences 同步并回读校验通过）。"
                +"重启目标应用后生效（先在 LSPosed 启用工坊并勾目标作用域）。";
        }catch(Exception e){ return "ERROR: "+e.getMessage(); }
    }


    /** 悬浮窗录制生成（v5.1.0）：事件文本 -> ui_rule 规则规格。
     *  纯逻辑走 RecordEngine（评分/状态机/影子默认/低置信禁用），
     *  前端只负责 logcat 分片拼装与保存，不复制一份生成逻辑。 */
    @JavascriptInterface
    public String recorderGenerate(String eventsText) { return PluginController.recorderGenerate(eventsText); }

    // ---- 抓包定位屏蔽（v5.3.1 合并版，方案 C）----
    // 纯逻辑在 CaptureBlock；这里只做文件落盘/重型锁/插件配置接线/回读确认。
    // P1-1 口径绑构建变体（personalBuild 盲注入标记），桥 mode 参数忽略；
    // P1-6 执行/方案不信前端：host/target 服务端复核、domainRule 服务端
    // 生成、置信度/定位/影子计数取服务端会话（最近导入/定位），插件
    // 类方法须与服务端定位证据逐字对上。DexKit/jadx 确认接主干后端，
    // 不可用明示降级。
}
