package com.lvmancang.apkaistudio;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
/** v9.1.4 五组 P1 Java 专项。 */
public class V914RuntimeVerifyFixTest {
    static int pass=0;
    static void ok(boolean c,String n){if(!c)throw new AssertionError("FAIL "+n);pass++;System.out.println("PASS "+n);}
    static String log(String pkg,String exc,String frame){
        return "1700000000.000  1  1 E AndroidRuntime: FATAL EXCEPTION: main\n"
        +"1700000000.000  1  1 E AndroidRuntime: Process: "+pkg+", PID: 1\n"
        +"1700000000.000  1  1 E AndroidRuntime: "+exc+": boom\n"
        +"1700000000.000  1  1 E AndroidRuntime:     at "+frame+"\n";}
    static RuntimeVerify.Input base(){
        RuntimeVerify.Input in=new RuntimeVerify.Input();
        in.apkBuilt=true;in.signatureOk=Boolean.TRUE;in.installOk=Boolean.TRUE;
        in.launchOk=Boolean.TRUE;in.crashFree=Boolean.TRUE;in.archived=Boolean.TRUE;
        in.smokeRequiredKnown=true;in.smokeRequired=false;return in;}
    static RuntimeVerify.Attempt at(String key,String launch){
        RuntimeVerify.Attempt a=new RuntimeVerify.Attempt();
        a.roundId="R";a.rootCauseKey=key;a.launchResult=launch;
        a.installResult="PASS";return a;}
    public static void main(String[] args)throws Exception{
        // P1-4 baseline empty
        RuntimeVerify.Crash cr=RuntimeVerify.classify(
            log("com.app.xqapp","java.lang.NoSuchMethodError","com.app.xqapp.Main.onCreate(Main.java:10)"),"com.app.xqapp");
        List<String> changed=Arrays.asList("smali/com/app/xqapp/Main.smali");
        RuntimeVerify.RootCause rc=RuntimeVerify.analyze(cr,changed,
            RuntimeVerify.classify("","com.app.xqapp"),false);
        ok(!"HIGH".equals(rc.confidence)&&rc.counter.toString().contains("不能当作基线未崩"),
            "P1-4 空基线日志不当未崩不HIGH");
        rc=RuntimeVerify.analyze(cr,Arrays.asList(""),null,false);
        ok(!rc.mappedToChanged,"P1-4 空修改清单不误映射");
        // classify other pkg
        RuntimeVerify.Crash other=RuntimeVerify.classify(
            log("com.other.app","java.lang.RuntimeException","com.other.Main.go(Main.java:1)"),"com.app.xqapp");
        ok(!other.found,"P1-4/P2 别的应用崩溃不冒充");
        // P1-3 smoke unknown / archived false / signature untested
        RuntimeVerify.Input in=base();in.smokeRequiredKnown=false;
        ok(!RuntimeVerify.evaluate(in).doneAllowed,"P1-3 冒烟未声明不DONE");
        in=base();in.archived=Boolean.FALSE;
        RuntimeVerify.Pipeline p=RuntimeVerify.evaluate(in);
        ok(RuntimeVerify.FAIL.equals(p.steps[6])&&!p.doneAllowed,"P1-3 归档失败S5.7 FAIL");
        in=base();in.signatureOk=null;
        ok(!RuntimeVerify.evaluate(in).doneAllowed
            &&RuntimeVerify.NOT_TESTED.equals(RuntimeVerify.evaluate(in).steps[1]),
            "P1-3 签名未测不PASS不DONE");
        in=base();in.apkBuilt=false;
        ok(RuntimeVerify.FAIL.equals(RuntimeVerify.evaluate(in).steps[0]),"P1-3 产物未实测通过S5.1 FAIL");
        // P1-2 ledger skip + rollback priority + key line strip
        String k1=RuntimeVerify.rootCauseKey(cr);
        RuntimeVerify.Crash cr2=RuntimeVerify.classify(
            log("com.app.xqapp","java.lang.NoSuchMethodError","com.app.xqapp.Main.onCreate(Main.java:99)"),"com.app.xqapp");
        ok(k1.equals(RuntimeVerify.rootCauseKey(cr2)),"P1-2 根因键行号移位不换根因");
        RuntimeVerify.Ledger led=new RuntimeVerify.Ledger();
        led.add(at(k1,"FAIL"));led.add(at(k1,"FAIL"));
        RuntimeVerify.Attempt nt=at(k1,"NOT_TESTED");nt.installResult="NOT_TESTED";led.add(nt);
        led.add(at(k1,"FAIL"));
        ok(led.consecutiveSameCauseFailures(k1)==3
            &&"STOP_DEEP_DIAGNOSIS".equals(led.decide(cr,cr,false)),
            "P1-2 未确认attempt不断连败3次停");
        RuntimeVerify.Ledger led2=new RuntimeVerify.Ledger();
        RuntimeVerify.Attempt to=at(k1,"FAIL");to.timedOut=true;led2.add(to);
        ok("ROLLBACK".equals(led2.decide(cr,cr2,true)),"P1-2 超时+新崩溃优先回滚");
        // canonical guard
        File tmp=Files.createTempDirectory("v914").toFile();
        try{
            File ws=new File(tmp,"ws");ws.mkdirs();
            File outside=new File(tmp,"outside.txt");
            Files.write(outside.toPath(),"KEEP".getBytes(StandardCharsets.UTF_8));
            boolean rejected=false;
            try{RuntimeVerify.backupFiles(ws,new File(tmp,"snap"),Arrays.asList("../outside.txt"));}
            catch(Exception e){rejected=true;}
            ok(rejected&&outside.isFile(),"P1-2/P2 backupFiles越界拒绝不删外部");
            Map<String,String> snap=new java.util.LinkedHashMap<String,String>();
            snap.put("../outside.txt","ABSENT");rejected=false;
            try{RuntimeVerify.rollbackFiles(ws,new File(tmp,"snap"),snap);}
            catch(Exception e){rejected=true;}
            ok(rejected&&outside.isFile(),"P1-2/P2 rollbackFiles越界拒绝");
            // releases completeness
            ok(new File("releases/9.1.4/bridge_api_manifest.json").isFile()
                &&new File("releases/9.1.3/bridge_api_manifest.json").isFile(),
                "P1-1 releases清单随包齐全");
        }finally{
            File[] kids=tmp.listFiles();if(kids!=null)for(File f:kids)f.delete();tmp.delete();
        }
        System.out.println("V914RuntimeVerifyFixTest PASS "+pass);
    }
}
