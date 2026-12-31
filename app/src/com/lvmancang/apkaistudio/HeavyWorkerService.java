package com.lvmancang.apkaistudio;
import android.app.Service;
import android.content.Intent;
import android.os.*;
import android.util.Log;
import java.io.File;
import java.util.*;
/** v6.6.0 重型隔离执行器：Manifest 声明 android:process=":heavy"，
 * 后台线程真执行 jadx/dexkit（HeavyJob），结果按 HeavyIsolation
 * 协议落盘到 files/heavy/；超时看门狗中断线程。
 * 完成以结果文件+产物哈希为准，不口头报成功。 */
public class HeavyWorkerService extends Service{
 private static final String TAG="HeavyWorker";
 public static final String EXTRA_TASK_ID="taskId";
 public static final String EXTRA_TASK_TYPE="taskType";
 public static final String EXTRA_TIMEOUT_MS="timeoutMs";
 public static final String EXTRA_MEMORY_MB="memoryMb";
 public static final String EXTRA_DEX_PATHS="dexPaths";
 public static final String EXTRA_PARAMS="params";
 public static final String EXTRA_GEN="gen";
 private static final java.util.concurrent.Semaphore SERIAL=new java.util.concurrent.Semaphore(1);
 private static volatile String lastStatus="IDLE: HeavyWorkerService 未收到任务";
 public static String lastStatus(){return lastStatus;}
 @Override public IBinder onBind(Intent intent){return null;}
 @Override public int onStartCommand(final Intent intent,int flags,final int startId){
  final String err=validate(intent);
  if(err!=null){lastStatus=err;Log.i(TAG,err);
   try{String tid=intent==null?null:intent.getStringExtra(EXTRA_TASK_ID);
    HeavyIsolation.resultFileName(tid);
    HeavyJob.writeOutcome(new File(getFilesDir(),"heavy"),tid,null,err,0,
     intent.getStringExtra(EXTRA_GEN),"FAILED");}catch(Throwable ignored){}
   stopSelf(startId);return START_NOT_STICKY;}
  final String taskId=intent.getStringExtra(EXTRA_TASK_ID);
  final String taskType=intent.getStringExtra(EXTRA_TASK_TYPE);
  final long timeoutMs=intent.getLongExtra(EXTRA_TIMEOUT_MS,-1L);
  final String gen=intent.getStringExtra(EXTRA_GEN);
  final java.util.concurrent.atomic.AtomicBoolean timedOut=new java.util.concurrent.atomic.AtomicBoolean(false);
  lastStatus="RUNNING: 重型任务 "+taskId+"（"+taskType+"）在 :heavy 执行中";
  final Thread th=new Thread(new Runnable(){public void run(){
   long t0=System.currentTimeMillis();
   File dir=new File(getFilesDir(),"heavy");
   boolean acquired=false;
   try{
    SERIAL.acquire();acquired=true;
    List<File> dexes=new ArrayList<File>();
    String paths=intent.getStringExtra(EXTRA_DEX_PATHS);
    java.util.ArrayList<String> pathList=intent.getStringArrayListExtra(EXTRA_DEX_PATHS);
    if(pathList!=null){for(String pth:pathList)if(pth!=null&&!pth.isEmpty())dexes.add(new File(pth));}
    else if(paths!=null)for(String pth:paths.split("\n"))if(!pth.trim().isEmpty())dexes.add(new File(pth.trim()));
    if(dexes.isEmpty())throw new IllegalArgumentException("未给 dexPaths，未执行");
    for(File f:dexes)if(!f.isFile())throw new IllegalArgumentException("dex 不存在："+f);
    Map<String,String> params=new HashMap<String,String>();
    Bundle b=intent.getBundleExtra(EXTRA_PARAMS);
    if(b!=null)for(String k:b.keySet()){Object v=b.get(k);if(v!=null)params.put(k,String.valueOf(v));}
    Runtime rt=Runtime.getRuntime();
    long used=rt.totalMemory()-rt.freeMemory();
    int memMb=intent.getIntExtra(EXTRA_MEMORY_MB,-1);
    if(memMb>0&&used>memMb*1024L*1024L)
     throw new IllegalStateException("隔离进程已用堆 "+(used/1048576)+"MB 超预算 "+memMb+"MB，未执行");
    String out=HeavyJob.execute(taskType,dexes,params,used,rt.maxMemory());
    long elapsed=System.currentTimeMillis()-t0;
    if(timedOut.get()||elapsed>timeoutMs||Thread.currentThread().isInterrupted()){
     HeavyJob.writeOutcome(dir,taskId,null,"超时 "+elapsed+"ms>"+timeoutMs+"ms，结果作废不报完成",elapsed,gen,"TIMEOUT");
     lastStatus="TIMEOUT: 重型任务 "+taskId+" 超时结果作废";
    }else{
     HeavyJob.writeOutcome(dir,taskId,out,null,elapsed,gen,"FAILED");
     lastStatus="DONE: 重型任务 "+taskId+" 结果已落盘";
    }
   }catch(Throwable e){
    try{HeavyJob.writeOutcome(dir,taskId,null,
      e.getClass().getSimpleName()+": "+String.valueOf(e.getMessage()),
      System.currentTimeMillis()-t0,gen,timedOut.get()?"TIMEOUT":"FAILED");}catch(Throwable ignored){}
    lastStatus="FAILED: 重型任务 "+taskId+" "+e.getMessage();
   }
   if(acquired)SERIAL.release();
   Log.i(TAG,lastStatus);
   stopSelf(startId);
  }},"heavy-"+taskId);
  th.setDaemon(true);th.start();
  new Handler(Looper.getMainLooper()).postDelayed(new Runnable(){
   public void run(){if(th.isAlive()){timedOut.set(true);th.interrupt();
    lastStatus="TIMEOUT: 重型任务 "+taskId+" 超 "+timeoutMs+"ms 已请求中断";}}
  },Math.max(1000L,timeoutMs));
  return START_NOT_STICKY;
 }
 String validate(Intent intent){
  if(intent==null)return "REJECTED: Intent 为空，未执行";
  String taskId=intent.getStringExtra(EXTRA_TASK_ID);
  String taskType=intent.getStringExtra(EXTRA_TASK_TYPE);
  long timeoutMs=intent.getLongExtra(EXTRA_TIMEOUT_MS,-1L);
  int memoryMb=intent.getIntExtra(EXTRA_MEMORY_MB,-1);
  try{HeavyIsolation.resultFileName(taskId);}
  catch(Exception e){return "REJECTED: taskId 非法("+taskId+")，未执行";}
  String v=HeavyIsolation.validateRequest(taskType,HeavyIsolation.HEAVY_PROCESS,timeoutMs,memoryMb);
  if(!v.startsWith("OK:"))return "REJECTED: "+v+"，未执行";
  if(!HeavyIsolation.executorSupported(taskType))
   return "REJECTED: 执行器只接入 jadx/dexkit/search/dex_index/smali/pack，类型「"+taskType+"」未执行";
  String gen=intent.getStringExtra(EXTRA_GEN);
  if(gen!=null&&!gen.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,63}"))
   return "REJECTED: gen 非法，未执行";
  return null;
 }
 String handle(Intent intent){
  String err=validate(intent);
  return err!=null?err:"ACCEPTED: 参数校验通过，执行器将异步执行，结果以结果文件为准";
 }
}
