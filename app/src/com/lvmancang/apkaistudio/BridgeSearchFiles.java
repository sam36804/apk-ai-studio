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
public abstract class BridgeSearchFiles extends BridgePack {
    BridgeSearchFiles(MainActivity host) { super(host); }
    @JavascriptInterface
    public String runShell(String cmd, boolean root) {
        return runShellTimeout(cmd, root, 60);
    }









    // Dex 搜索：mode=strings/classes/methods，关键词子串（忽略大小写）

    // Dex 搜索：逐 dex 读入、逐 dex 调 DexTools.search、逐 dex catch，
    // 单个畸形 dex 不拖垮整次搜索；total 为真实总数，hits 截断时注明。
    @JavascriptInterface
    public String dexSearch(final String apkPath, final String keyword,
                            final String mode) {
        return withHeavyLock("dex_search", new java.util.concurrent.Callable<String>() {
            public String call() { return dexSearchLocked(apkPath, keyword, mode); }
        });
    }
    String dexSearchLocked(String apkPath,String keyword,String mode){
        try{
            if(keyword==null||keyword.trim().isEmpty()) return "ERROR: 填关键词";
            int dexMode = "classes".equals(mode) ? DexTools.MODE_CLASS
                    : "methods".equals(mode) ? DexTools.MODE_METHOD
                    : "all".equals(mode) ? DexTools.MODE_ALL
                    : DexTools.MODE_STRING;
            // 先只收集 dex 清单（名字+来源），不把全部 dex 一次读进内存
            java.util.List<String> dexNames=new ArrayList<String>();
            File src=new File(apkPath==null?"":apkPath);
            ZipFile zip=null;
            if(src.isDirectory()){
                File[] fs=src.listFiles();
                if(fs!=null){
                    java.util.Arrays.sort(fs);
                    for(File f:fs)if(f.isFile()&&f.getName().toLowerCase().endsWith(".dex"))
                        dexNames.add(f.getName());
                }
                if(dexNames.isEmpty())return "ERROR: 工作区目录下没有 .dex 文件："+apkPath;
            }else if(src.isFile()&&src.getName().toLowerCase().endsWith(".dex")){
                dexNames.add(src.getName());
            }else if(src.isFile()){
                String dup=ZipGuard.findDuplicate(src);
                if(dup!=null)return "ERROR: "+ZipGuard.duplicateError(dup);
                zip=new ZipFile(src);
                Enumeration<? extends ZipEntry> en=zip.entries();
                while(en.hasMoreElements()){
                    ZipEntry e=en.nextElement();
                    if(e.getName().endsWith(".dex"))dexNames.add(e.getName());
                }
                java.util.Collections.sort(dexNames);
                if(dexNames.isEmpty()){zip.close();return "ERROR: APK 内没有 .dex："+apkPath;}
            }else return "ERROR: 路径不存在："+apkPath;
            JSONArray hits=new JSONArray();
            JSONArray errors=new JSONArray();
            int total=0, searched=0;
            int definedHits=0, referencedHits=0, skippedTypes=0;
            String scope="";
            final int HIT_CAP=300;
            /* v4.4.30 dex_search OOM:此前整份读 dex 不过内存守卫、
             * zip 路径 ByteArrayOutputStream 翻倍拷贝、OOM(Error)
             * 不被 catch(Exception) 接住直接变 RuntimeException。
             * 现:高压先清 dex 索引缓存(xref/method_detail 驻留)
             * +GC 提示;逐 dex 按大小过 canHoldWhole,不过则清缓存
             * 重查,仍不过跳过该 dex 明示(部分结果不崩);zip 按
             * 条目精确大小读入不翻倍;逐 dex catch Throwable。 */
            if(MemoryGuard.heapPressure(MemoryGuard.usedHeap(),
                    MemoryGuard.maxHeap())){
                dexIndexCache.clear(); Runtime.getRuntime().gc();
            }
            try{
                for(String dexName:dexNames){
                    host.checkInterrupted();
                    byte[] data=null;
                    try{
                        long dexSize;
                        if(zip!=null){
                            ZipEntry e=zip.getEntry(dexName);
                            dexSize=e==null?-1:e.getSize();
                        }else if(src.isDirectory()){
                            dexSize=new File(src,dexName).length();
                        }else dexSize=src.length();
                        if(dexSize>Integer.MAX_VALUE-8)
                            throw new java.io.IOException("dex 过大 "
                                    +dexSize+" 字节,跳过");
                        if(dexSize>=0&&!MemoryGuard.canHoldWhole(
                                MemoryGuard.usedHeap(),
                                MemoryGuard.maxHeap(),dexSize)){
                            dexIndexCache.clear(); Runtime.getRuntime().gc();
                            if(!MemoryGuard.canHoldWhole(
                                    MemoryGuard.usedHeap(),
                                    MemoryGuard.maxHeap(),dexSize)){
                                errors.put(dexName+": 内存守卫跳过"
                                        +"(dex "+dexSize+" 字节,堆已用 "
                                        +MemoryGuard.usedHeap()+"/"
                                        +MemoryGuard.maxHeap()
                                        +"),未搜该 dex 防 OOM");
                                continue;
                            }
                        }
                        if(zip!=null){
                            ZipEntry e=zip.getEntry(dexName);
                            InputStream in=zip.getInputStream(e);
                            try{
                                if(dexSize>=0){
                                    data=new byte[(int)dexSize];
                                    int off=0,n;
                                    while(off<data.length&&(n=in.read(
                                            data,off,data.length-off))>0)
                                        off+=n;
                                    if(off!=data.length)
                                        throw new java.io.IOException(
                                                "dex 读取不完整 "+off
                                                +"/"+data.length);
                                }else{
                                    java.io.ByteArrayOutputStream bos=
                                            new java.io.ByteArrayOutputStream();
                                    byte[] buf=new byte[65536]; int n;
                                    while((n=in.read(buf))>0)
                                        bos.write(buf,0,n);
                                    data=bos.toByteArray();
                                }
                            }finally{ in.close(); }
                        }else if(src.isDirectory()){
                            data=java.nio.file.Files.readAllBytes(
                                    new File(src,dexName).toPath());
                        }else{
                            data=java.nio.file.Files.readAllBytes(src.toPath());
                        }
                        int remaining=HIT_CAP-hits.length();
                        DexTools.SearchResult r=DexTools.search(
                                data,keyword.trim(),dexMode,Math.max(1,remaining));
                        searched++;
                        total+=r.total;
                        definedHits+=r.classDefinedHits;
                        referencedHits+=r.classReferencedHits;
                        skippedTypes+=r.skippedMalformedTypes;
                        if(!r.scope.isEmpty())scope=r.scope;
                        for(String h:r.hits){
                            if(hits.length()>=HIT_CAP)break;
                            String shown=h.length()>500
                                    ? h.substring(0,500)+"\u2026(\u5171"+h.length()+"\u5b57)" : h;
                            hits.put(dexName+"  "+shown);
                        }
                    }catch(Throwable e){
                        if(e instanceof InterruptedException)
                            throw (InterruptedException)e;
                        if(e instanceof OutOfMemoryError)
                            dexIndexCache.clear();
                        errors.put(dexName+": "+(e.getMessage()==null
                                ? e.getClass().getSimpleName() : e.getMessage()));
                    }finally{ data=null; }
                }
            }finally{ if(zip!=null)try{zip.close();}catch(Exception ignored){} }
            JSONObject o=new JSONObject();
            o.put("total",total);o.put("hits",hits);
            o.put("truncated",total>hits.length());
            o.put("dexCount",dexNames.size());o.put("searchedDex",searched);
            o.put("errors",errors);
            o.put("classDefinedHits",definedHits);
            o.put("classReferencedHits",referencedHits);
            o.put("skippedMalformedTypes",skippedTypes);
            o.put("scope",scope);
            if(searched==0&&errors.length()>0)
                return "ERROR: 全部 dex 搜索失败: "+errors.optString(0);
            return o.toString();
        }catch(InterruptedException e){return "ERROR: 已取消";}
        catch(Throwable e){
            if(e instanceof OutOfMemoryError)dexIndexCache.clear();
            return "ERROR: "+(e.getMessage()==null
                    ? e.getClass().getSimpleName() : e.getMessage());
        }
    }


    /** v7.4.0 搜索命中净化：控制字符换 �，超长行截断明示原长。 */
    String cleanSearchLine(String line) {
        String t = line == null ? "" : line.trim();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            sb.append(c < 0x20 || c == 0x7f ? '\ufffd' : c);
        }
        String clean = sb.toString();
        if (clean.length() > 500)
            clean = clean.substring(0, 500)
                    + "…(行截断，共" + clean.length() + "字)";
        return clean;
    }
    boolean bytesContainNul(byte[] b) {
        if (b == null) return false;
        int n = Math.min(b.length, 8192);
        for (int i = 0; i < n; i++) if (b[i] == 0) return true;
        return false;
    }
    // 工作区全文搜索（文本文件，限 200 条）
    @JavascriptInterface
    public String searchWorkspace(final String ws, final String keyword) {
        return withHeavyLock("search_workspace", new java.util.concurrent.Callable<String>() {
            public String call() { return searchWorkspaceLocked(ws, keyword); }
        });
    }
    String searchWorkspaceLocked(String ws,String keyword){
        try{
            JSONArray hits=new JSONArray();
            int[] binarySkipped=new int[2]; // [二进制跳过, 超大小跳过]
            searchDir(new File(ws),keyword.toLowerCase(),hits,binarySkipped);
            JSONObject o=new JSONObject();o.put("hits",hits);
            o.put("binarySkipped",binarySkipped[0]);
            o.put("largeSkipped",binarySkipped[1]);
            o.put("truncated",hits.length()>=200);return o.toString();
        }catch(InterruptedException e){return "ERROR: 已取消";}
        catch(Exception e){return "ERROR: "+e.getMessage();}
    }
    void searchDir(File dir,String kw,JSONArray hits,int[] binarySkipped)throws Exception{
        host.checkInterrupted();
        if(hits.length()>=200||dir==null)return;
        File[] fs=dir.listFiles(); if(fs==null)return;
        for(File f:fs){
            host.checkInterrupted();
            if(hits.length()>=200)return;
            String dn=f.getName();
            if(dn.equals(".snapshots")||dn.equals("out")||dn.equals(".sandbox")||dn.equals("_splits"))continue;
            if(isSymlink(f))continue;
            if(f.isDirectory()){searchDir(f,kw,hits,binarySkipped);continue;}
            String n=f.getName().toLowerCase();
            if(!(n.endsWith(".xml")||n.endsWith(".json")||n.endsWith(".txt")||n.endsWith(".html")||n.endsWith(".js")||n.endsWith(".java")||n.endsWith(".smali")||n.endsWith(".properties")||n.endsWith(".md")))continue;
            if(f.length()>512*1024){binarySkipped[1]++;continue;}
            byte[] raw=java.nio.file.Files.readAllBytes(f.toPath());
            if(bytesContainNul(raw)){binarySkipped[0]++;continue;}
            String[] lines=new String(raw,"UTF-8").split("\n");
            for(int i=0;i<lines.length;i++)
                if(lines[i].toLowerCase().contains(kw)&&lines[i].indexOf(0)<0){
                    hits.put(f.getAbsolutePath()+":"+(i+1)+"  "+cleanSearchLine(lines[i]));
                    if(hits.length()>=200)return;
                }
        }
    }

    // 文件操作：create/mkdir/delete/rename（rename 的 arg 为新名）

    @JavascriptInterface
    public String fileOp(String op,String path,String arg){
        // 源/目标可能属两个工作区：按根路径排序取锁防死锁
        java.util.List<String> roots = new ArrayList<String>();
        String r1 = wsRootForPath(path);
        if (r1 != null) roots.add(r1);
        if (("copy".equals(op) || "move".equals(op)) && arg != null) {
            String r2 = wsRootForPath(arg);
            if (r2 != null && !roots.contains(r2)) roots.add(r2);
        }
        java.util.Collections.sort(roots);
        java.util.List<java.util.concurrent.locks.ReentrantLock> held =
                new ArrayList<java.util.concurrent.locks.ReentrantLock>();
        try {
            for (String r : roots) held.add(lockWs(r));
        } catch (InterruptedException e) {
            for (java.util.concurrent.locks.ReentrantLock l : held) l.unlock();
            Thread.currentThread().interrupt();
            return "ERROR: 已取消（等待同工作区锁时取消，未做修改）";
        }
        try { return fileOpLocked(op, path, arg); }
        finally {
            for (int i = held.size() - 1; i >= 0; i--) held.get(i).unlock();
        }
    }
    String fileOpLocked(String op,String path,String arg){
        boolean mutating = false;
        try{
            host.checkInterrupted();
            File f=new File(path);
            if("create".equals(op)){
                if(lexists(f))return "ERROR: 已存在: "+path;
                String mut=mutationGuard("create",path);
                if(mut==null)captureChecked(path);
                if(f.getParentFile()!=null)f.getParentFile().mkdirs();
                boolean okc=f.createNewFile();
                return okc?"OK"+rollbackScopeNote(path)+mutationDone(mut):"ERROR: 创建失败";}
            if("mkdir".equals(op)){
                if(lexists(f))return "ERROR: 已存在: "+path;
                String mut=mutationGuard("mkdir",path);
                if(mut==null)captureChecked(path);
                boolean okm=f.mkdirs()&&f.isDirectory();
                return okm?"OK"+rollbackScopeNote(path)+mutationDone(mut):"ERROR: 创建失败";}
            if("delete".equals(op)){
                if(!lexists(f))return "ERROR: 不存在: "+path;
                String mut=mutationGuard("delete",path);
                if(mut==null)captureChecked(path);
                mutating=true;
                boolean okd=deleteRecChecked(f);
                return okd?"OK"+rollbackScopeNote(path)+mutationDone(mut)
                        :"PARTIAL 删除未完成（部分文件可能已删）: "+path;}
            if("copy".equals(op)||"move".equals(op)){
                if(arg==null||arg.trim().isEmpty())return "ERROR: 目标路径为空";
                if(!lexists(f))return "ERROR: 源不存在: "+path;
                File dst=new File(arg);
                String srcLex=f.getAbsoluteFile().toPath().normalize().toString();
                String dstLex=dst.getAbsoluteFile().toPath().normalize().toString();
                if(srcLex.equals(dstLex))return "ERROR: 源与目标相同";
                if(f.isDirectory()&&!isSymlink(f)
                        &&(dstLex+File.separator).startsWith(srcLex+File.separator))
                    return "ERROR: 不能复制/移动到自己的子目录";
                if(lexists(dst)&&!isSymlink(dst)&&!isSymlink(f)
                        &&f.isDirectory()!=dst.isDirectory())
                    return "ERROR: 源与目标类型不同（文件/目录），未覆盖";
                // 覆盖目标与移动源都先捕获，捕获失败不执行
                String mutDst=mutationGuard(op+"_dst",arg);
                if(mutDst==null)captureChecked(arg);
                String mutSrc=null;
                if("move".equals(op)){mutSrc=mutationGuard("move_src",path);
                    if(mutSrc==null)captureChecked(path);}
                if(dst.getParentFile()!=null)dst.getParentFile().mkdirs();
                mutating=true;
                // 临时名复制成功才换入、旧目标备份回滚，不先删目标
                if("move".equals(op)) Packer.moveReplace(f,dst);
                else Packer.copyReplace(f,dst);
                if(!lexists(dst))return "ERROR: 操作后目标不存在: "+dst.getAbsolutePath();
                return "OK 已"+("move".equals(op)?"移动":"复制")+"到 "+dst.getAbsolutePath()
                        +rollbackScopeNote(arg)
                        +("move".equals(op)?rollbackScopeNote(path):"")
                        +mutationDone(mutDst)+mutationDone(mutSrc);}
            if("rename".equals(op)){
                if(arg==null||arg.contains("/")||arg.contains("\\")
                        ||arg.equals(".")||arg.equals("..")
                        ||arg.trim().isEmpty())return "ERROR: 新名不合法";
                if(!lexists(f))return "ERROR: 源不存在: "+path;
                File dst=new File(f.getParentFile(),arg);
                if(f.getAbsoluteFile().toPath().normalize().equals(
                        dst.getAbsoluteFile().toPath().normalize()))
                    return "ERROR: 新名与原名相同";
                String mutDst=mutationGuard("rename_dst",dst.getAbsolutePath());
                if(mutDst==null)captureChecked(dst.getAbsolutePath());
                String mutSrc=mutationGuard("rename_src",path);
                if(mutSrc==null)captureChecked(path);
                mutating=true;
                // 不先删目标：临时名复制成功再备份换入，失败可恢复；
                // 仅改大小写走两段式，事后校验目标存在才报 OK
                Packer.moveReplace(f,dst);
                return lexists(dst)?"OK"+rollbackScopeNote(dst.getAbsolutePath())+mutationDone(mutDst)+mutationDone(mutSrc):"ERROR: 改名后目标不存在: "+dst.getAbsolutePath();}
            return "ERROR: 未知操作";
        }catch(InterruptedException e){
            return mutating
                ? "PARTIAL 已取消（已复制/删除的部分保留，未完成；源未在复制完成前删除）"
                : "ERROR: 已取消（未做修改）";}
        catch(Exception e){return "ERROR: "+e.getMessage();}
    }

    /**
     * 递归复制：符号链接复制链接本身（不跟随目标）；目标是链接时先删链接
     * 再写（不写穿）；目录 listFiles 为 null 明确抛错（调用方 move 时
     * 因此不会删源）；单文件走临时文件+改名，取消/失败不留半截目标文件。
     */
    void copyRec(File src,File dst)throws Exception{
        host.checkInterrupted();
        if(isSymlink(src)){
            java.nio.file.Path target=java.nio.file.Files.readSymbolicLink(src.toPath());
            if(lexists(dst)&&!deleteRec(dst))
                throw new java.io.IOException("目标已存在且删不掉，未复制链接: "+dst);
            if(dst.getParentFile()!=null)dst.getParentFile().mkdirs();
            java.nio.file.Files.createSymbolicLink(dst.toPath(),target);
            return;
        }
        if(src.isDirectory()){
            if(lexists(dst)&&!dst.isDirectory())
                throw new java.io.IOException("目标是文件、源是目录，类型冲突未覆盖: "+dst);
            dst.mkdirs();
            if(!dst.isDirectory())
                throw new java.io.IOException("建目录失败: "+dst);
            File[] c=src.listFiles();
            if(c==null)throw new java.io.IOException(
                    "无法列出目录，复制中止（源未删）: "+src);
            java.util.Arrays.sort(c);
            for(File x:c)copyRec(x,new File(dst,x.getName()));
        }else if(src.isFile()){
            if(lexists(dst)&&dst.isDirectory()&&!isSymlink(dst))
                throw new java.io.IOException("目标是目录、源是文件，类型冲突未覆盖: "+dst);
            File parent=dst.getAbsoluteFile().getParentFile();
            if(parent!=null)parent.mkdirs();
            File tmp=new File(parent,dst.getName()+".copy-tmp-"+System.nanoTime());
            try{
                FileInputStream in=new FileInputStream(src);
                try{
                    FileOutputStream out=new FileOutputStream(tmp);
                    try{
                        byte[] buf=new byte[65536];int n;long done=0;
                        while((n=in.read(buf))>0){
                            out.write(buf,0,n);done+=n;
                            if(done%(8L*1024*1024)<65536)host.checkInterrupted();
                        }
                    }finally{out.close();}
                }finally{in.close();}
                host.checkInterrupted();
                Packer.renameReplace(tmp,dst);
            }catch(Exception e){tmp.delete();throw e;}
        }else{
            throw new java.io.IOException("源不存在或不是普通文件/目录/链接: "+src);
        }
    }
    /** 删除：符号链接只删链接本身，绝不跟随删目标；列不出目录返回 false 不假装。 */
    boolean deleteRec(File f){
        if(isSymlink(f))return f.delete()||!lexists(f);
        if(f.isDirectory()){
            File[] c=f.listFiles();
            if(c==null)return false;
            boolean ok=true;
            for(File x:c)if(!deleteRec(x))ok=false;
            return f.delete()&&ok||!lexists(f);
        }
        return f.delete()||!lexists(f);
    }
    boolean deleteRecChecked(File f)throws Exception{
        host.checkInterrupted();
        if(isSymlink(f))return f.delete()||!lexists(f);
        if(f.isDirectory()){
            File[] c=f.listFiles();
            if(c==null)return false;
            boolean ok=true;
            for(File x:c)if(!deleteRecChecked(x))ok=false;
            return f.delete()&&ok||!lexists(f);
        }
        return f.delete()||!lexists(f);
    }

    // 应用操作：launch/forceStop/clearData/install

    @JavascriptInterface
    public String appAction(String action,String pkg,String path){
        try{
            host.checkInterrupted();
            if("launch".equals(action))return launchApp(pkg);
            if(!isValidPkg(pkg))return "ERROR: 包名不合法";
            if("forceStop".equals(action)||"clearData".equals(action)){
                String cmd="forceStop".equals(action)
                        ? "am force-stop "+pkg : "pm clear "+pkg;
                MainActivity.CmdResult r=host.runSu(cmd,30000);
                String out=(r.out+r.err).trim();
                if(r.cancelled)return "PARTIAL 已取消，命令可能已执行: "+cmd
                        +(out.isEmpty()?"":"\n"+out);
                if(r.timeout)return "PARTIAL 命令超时，结果未知: "+cmd
                        +(out.isEmpty()?"":"\n"+out);
                if(r.exit!=0)
                    return "ERROR: "+cmd+" 失败 [exit="+r.exit+"]"
                            +(out.isEmpty()?"":"\n"+out);
                if("clearData".equals(action)&&!out.contains("Success"))
                    return "ERROR: 清除数据失败\n"+out;
                return "OK "+cmd+(out.isEmpty()?"":"\n"+out);
            }
            if("install".equals(action))return installApk(path,pkg,false);
            return "ERROR: 未知操作";
        }catch(InterruptedException e){return "ERROR: 已取消";}
        catch(Exception e){return "ERROR: "+e.getMessage();}
    }


    // 生成 LSPosed 脚本插件模板（原创骨架，部署到插件目录自行改）
}
