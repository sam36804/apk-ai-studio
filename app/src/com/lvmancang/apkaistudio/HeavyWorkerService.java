package com.lvmancang.apkaistudio;
import android.app.Service;
import android.content.Intent;
import android.os.*;
import android.util.Log;
import java.io.File;
import java.io.FileOutputStream;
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
 public static final String EXTRA_CANCEL="cancel";
 /** 等线程响应中断的时间；超过就结束整个 :heavy 进程，native 调用不理会中断。 */
 private static final long KILL_AFTER_MS=5000L;
 private static final class Job{Thread th;String gen;final java.util.concurrent.atomic.AtomicReference<String> stop=new java.util.concurrent.atomic.AtomicReference<String>("");}
 private static final Map<String,Job> JOBS=new java.util.concurrent.ConcurrentHashMap<String,Job>();
 private final Handler main=new Handler(Looper.getMainLooper());
 private int lastStartId;
 public static String lastStatus(){return lastStatus;}
 private void stopJob(final String taskId,final Job job,String how){
  if(!job.stop.compareAndSet("",how))return;
  job.th.interrupt();
  lastStatus=how+": 重型任务 "+taskId+" 已请求停止";
  main.postDelayed(new Runnable(){public void run(){
   if(!job.th.isAlive())return;
   File dir=new File(getFilesDir(),"heavy");
   for(Map.Entry<String,Job> e:JOBS.entrySet()){boolean self=e.getValue()==job;
    try{HeavyJob.writeOutcome(dir,e.getKey(),null,self?"线程不响应中断，已结束隔离进程"
      :"隔离进程为停止任务 "+taskId+" 而结束，请重新提交",0,e.getValue().gen,self?job.stop.get():"FAILED");}
    catch(Exception x){Log.w(TAG,"结果写入失败",x);}}
   android.os.Process.killProcess(android.os.Process.myPid());
  }},KILL_AFTER_MS);
 }
 private void stopWhenIdle(){main.post(new Runnable(){public void run(){if(JOBS.isEmpty())stopSelf(lastStartId);}});}
 @Override public IBinder onBind(Intent intent){return null;}
 @Override public int onStartCommand(final Intent intent,int flags,final int startId){
  lastStartId=startId;
  if(intent!=null&&intent.getBooleanExtra(EXTRA_CANCEL,false)){
   String id=intent.getStringExtra(EXTRA_TASK_ID);Job j=id==null?null:JOBS.get(id);
   if(j!=null)stopJob(id,j,"CANCELLED");else stopWhenIdle();
   return START_NOT_STICKY;}
  final String err=validate(intent);
  if(err!=null){lastStatus=err;Log.i(TAG,err);
   try{String tid=intent==null?null:intent.getStringExtra(EXTRA_TASK_ID);
    HeavyIsolation.resultFileName(tid);
    HeavyJob.writeOutcome(new File(getFilesDir(),"heavy"),tid,null,err,0,
     intent.getStringExtra(EXTRA_GEN),"FAILED");}catch(Throwable ignored){}
   stopWhenIdle();return START_NOT_STICKY;}
  final String taskId=intent.getStringExtra(EXTRA_TASK_ID);
  final String taskType=intent.getStringExtra(EXTRA_TASK_TYPE);
  final long timeoutMs=intent.getLongExtra(EXTRA_TIMEOUT_MS,-1L);
  final String gen=intent.getStringExtra(EXTRA_GEN);
  final Job job=new Job();job.gen=gen;
  lastStatus="RUNNING: 重型任务 "+taskId+"（"+taskType+"）在 :heavy 执行中";
  final Thread th=new Thread(new Runnable(){public void run(){
   long t0=System.currentTimeMillis();
   File dir=new File(getFilesDir(),"heavy");
   boolean acquired=false;
   try{
    SERIAL.acquire();acquired=true;
    if(dir.isDirectory())new FileOutputStream(HeavyJob.runningFile(dir,taskId)).close();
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
    Runtime.getRuntime().gc(); // 上一个任务的垃圾会让内存守卫误拒；Android 的 System.gc() 默认不回收
    long used=rt.totalMemory()-rt.freeMemory();
    int memMb=intent.getIntExtra(EXTRA_MEMORY_MB,-1);
    if(memMb>0&&used>memMb*1024L*1024L)
     throw new IllegalStateException("隔离进程已用堆 "+(used/1048576)+"MB 超预算 "+memMb+"MB，未执行");
    String out=HeavyJob.execute(taskType,dexes,params,used,rt.maxMemory());
    long elapsed=System.currentTimeMillis()-t0;
    if(!job.stop.get().isEmpty()){
     HeavyJob.writeOutcome(dir,taskId,null,"已停止，结果作废",elapsed,gen,job.stop.get());
     lastStatus=job.stop.get()+": 重型任务 "+taskId+" 结果作废";
    }else{
     HeavyJob.writeOutcome(dir,taskId,out,null,elapsed,gen,"FAILED");
     lastStatus="DONE: 重型任务 "+taskId+" 结果已落盘";
    }
   }catch(Throwable e){
    try{HeavyJob.writeOutcome(dir,taskId,null,
      e.getClass().getSimpleName()+": "+String.valueOf(e.getMessage()),
      System.currentTimeMillis()-t0,gen,job.stop.get().isEmpty()?"FAILED":job.stop.get());}
    catch(Exception x){Log.w(TAG,"结果写入失败",x);}
    lastStatus="FAILED: 重型任务 "+taskId+" "+e.getMessage();
   }
   HeavyJob.runningFile(dir,taskId).delete();
   if(acquired)SERIAL.release();
   JOBS.remove(taskId,job);
   Log.i(TAG,lastStatus);
   stopWhenIdle();
  }},"heavy-"+taskId);
  job.th=th;JOBS.put(taskId,job);
  th.setDaemon(true);th.start();
  main.postDelayed(new Runnable(){
   public void run(){if(th.isAlive())stopJob(taskId,job,"TIMEOUT");}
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
