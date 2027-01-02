package com.lvmancang.apkaistudio;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
/** 10.0.0 Java 专项：ApkChain 画像/产物验证/安装预检/冒烟计划 + 接线。 */
public class V918ApkChainTest {
 static int pass;
 static void ok(boolean c,String m){if(!c)throw new AssertionError(m);
  pass++;System.out.println("PASS [v918] "+m);}
 static File makeApk(String dexMagic,long dexSizeField)throws Exception{
  File f=File.createTempFile("v918",".apk");
  try(ZipOutputStream z=new ZipOutputStream(new FileOutputStream(f))){
   z.putNextEntry(new ZipEntry("AndroidManifest.xml"));
   z.write(new byte[]{3,0,8,0});z.closeEntry();
   byte[] dex=new byte[200];
   System.arraycopy(dexMagic.getBytes("UTF-8"),0,dex,0,4);
   long sz=dexSizeField>0?dexSizeField:dex.length;
   dex[32]=(byte)sz;dex[33]=(byte)(sz>>8);dex[34]=(byte)(sz>>16);dex[35]=(byte)(sz>>24);
   z.putNextEntry(new ZipEntry("classes.dex"));z.write(dex);z.closeEntry();
   z.putNextEntry(new ZipEntry("classes2.dex"));z.write(dex);z.closeEntry();
   z.putNextEntry(new ZipEntry("lib/arm64-v8a/libx.so"));
   z.write(new byte[]{1,2,3});z.closeEntry();
   z.putNextEntry(new ZipEntry("resources.arsc"));
   z.write(new byte[16]);z.closeEntry();
  } return f;
 }
 public static void main(String[] a)throws Exception{
  File apk=makeApk("dex\n",0);
  ApkChain.Profile p=ApkChain.profile(apk);
  ok(p.dexCount==2,"多 DEX 画像 dex=2");
  ok(p.abis.contains("arm64-v8a"),"Native ABI 画像");
  ok(p.sha256.length()==64,"画像含 SHA-256");
  ok(p.hasResources&&p.resourcesBytes==16,"资源摘要");
  ok(p.unknown.toString().contains("certDigest"),"未知字段明示不猜测");
  File bad=makeApk("nope",0);
  ok(!ApkChain.profile(bad).problems.isEmpty(),"坏 DEX magic 判问题");
  File badSize=makeApk("dex\n",9999);
  ok(ApkChain.profile(badSize).problems.toString().contains("file_size"),
     "DEX header 大小不一致判问题");
  ok(ApkChain.verifyArtifact(apk,null,0,System.currentTimeMillis()+60000)
     .toString().contains("旧 APK"),"旧产物冒充新产物拒绝");
  ok(!ApkChain.verifyArtifact(new File("/nonexistent.apk"),null,0,0).isEmpty(),
     "产物不存在判失败不只看存在");
  ApkChain.Profile q=new ApkChain.Profile();
  q.pkg="com.x";q.versionCode=10;q.minSdk=30;q.abis.add("x86_64");
  ApkChain.Preflight pf=ApkChain.preflight(q,20,"aaaabbbbccccdddd",
    "1111222233334444",28,new String[]{"arm64-v8a"},false);
  ok(pf.blocks.size()>=3,"预检 block: minSdk/ABI/签名不一致 "+pf.blocks);
  ok(pf.warns.toString().contains("降级"),"降级安装明示");
  ApkChain.Preflight pf2=ApkChain.preflight(q,5,"aaaa","bbbb",34,
    new String[]{"x86_64"},true);
  ok(pf2.blocks.isEmpty()&&pf2.warns.toString().contains("清数据"),
     "授权卸载签名不一致明示清数据不 block");
  ok(ApkChain.validateSmokePlan("launch expect=首页 timeout=10s").isEmpty(),
     "冒烟计划合法通过");
  ok(!ApkChain.validateSmokePlan("pay expect=ok timeout=5s").isEmpty(),
     "冒烟未授权支付拒绝");
  ok(ApkChain.validateSmokePlan("launch").size()>=2,"冒烟缺预期/超时拒绝");
  String pack=new String(Files.readAllBytes(Paths.get(
    "app/src/com/lvmancang/apkaistudio/BridgePack.java")),"UTF-8");
  String inst=new String(Files.readAllBytes(Paths.get(
    "app/src/com/lvmancang/apkaistudio/BridgeInstall.java")),"UTF-8");
  ok(pack.contains("ApkChain.verifyArtifact"),"打包生产链接产物验证");
  ok(inst.contains("ApkChain.preflight"),"安装生产链接预检");
  System.out.println("V918_PASS "+pass);
 }
}
