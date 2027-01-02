package com.lvmancang.apkaistudio;

import java.io.File;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** 9.1.8 APK 修改/构建/签名/安装/运行闭环：结构化画像、产物验证、
 * 安装前兼容预检、冒烟计划校验。纯逻辑（无 Android 依赖）可桌面测；
 * 生产调用方 BridgePack（打包后产物验证）与 BridgeInstall（安装前预检）。
 * 无法识别字段标 unknown，不猜测。 */
public final class ApkChain {
    private ApkChain() {}
    public static final String VERSION = "10.0.0";

    public static final class Profile {
        public String sha256 = "unknown", pkg = "unknown";
        public String versionName = "unknown";
        public long versionCode = -1;
        public int minSdk = -1, targetSdk = -1;
        public String entryActivity = "unknown";
        public int dexCount, componentCount, permissionCount;
        public long resourcesBytes = -1;
        public boolean splitDeclared, hasManifest, hasResources;
        public final List<String> dex = new ArrayList<String>();
        public final List<String> abis = new ArrayList<String>();
        public final List<String> problems = new ArrayList<String>();
        public final List<String> unknown = new ArrayList<String>();
        public String summary() {
            return "APK画像 sha256=" + sha256 + " pkg=" + pkg
                + " version=" + versionName + "/" + versionCode
                + " minSdk=" + (minSdk < 0 ? "unknown" : minSdk)
                + " targetSdk=" + (targetSdk < 0 ? "unknown" : targetSdk)
                + " dex=" + dexCount + dex + " abi=" + abis
                + " components=" + componentCount
                + " permissions=" + permissionCount
                + " entry=" + entryActivity
                + " splitDeclared=" + splitDeclared
                + " resources=" + (hasResources ? resourcesBytes + "B" : "unknown")
                + (unknown.isEmpty() ? "" : " unknown=" + unknown);
        }
    }

    public static Profile profile(File apk) {
        Profile p = new Profile();
        if (apk == null || !apk.isFile()) {
            p.problems.add("APK 文件不存在"); p.unknown.add("all"); return p;
        }
        try { p.sha256 = sha256(apk); }
        catch (Exception e) { p.problems.add("SHA-256 计算失败: " + e.getMessage()); }
        Set<String> abiSet = new LinkedHashSet<String>();
        try (ZipFile z = new ZipFile(apk)) {
            Enumeration<? extends ZipEntry> en = z.entries();
            byte[] manifest = null;
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                String n = e.getName();
                if (n.equals("AndroidManifest.xml")) {
                    p.hasManifest = true;
                    manifest = readCapped(z, e, 16 * 1024 * 1024);
                } else if (n.matches("classes[0-9]*\\.dex")) {
                    p.dex.add(n + "(" + e.getSize() + "B)");
                    String dp = dexProblem(z, e);
                    if (dp != null) p.problems.add(n + " " + dp);
                } else if (n.startsWith("lib/") && n.endsWith(".so")) {
                    String[] parts = n.split("/");
                    if (parts.length >= 3) abiSet.add(parts[1]);
                } else if (n.equals("resources.arsc")) {
                    p.hasResources = true; p.resourcesBytes = e.getSize();
                }
            }
            p.dexCount = p.dex.size(); p.abis.addAll(abiSet);
            if (!p.hasManifest) p.problems.add("缺 AndroidManifest.xml");
            if (p.dexCount == 0) p.problems.add("无 classes*.dex，DEX 不可读/缺失");
            if (manifest != null) {
                try {
                    Axml.Info i = Axml.parse(manifest);
                    if (i.pkg != null) p.pkg = i.pkg; else p.unknown.add("packageName");
                    if (i.versionName != null && !i.versionNameIsRef)
                        p.versionName = i.versionName; else p.unknown.add("versionName");
                    p.versionCode = Axml.effectiveVersionCode(i);
                    if (p.versionCode < 0) p.unknown.add("versionCode");
                    p.minSdk = i.minSdkVersion; p.targetSdk = i.targetSdkVersion;
                    if (p.minSdk < 0) p.unknown.add("minSdk");
                    if (p.targetSdk < 0) p.unknown.add("targetSdk");
                    p.componentCount = i.components.size();
                    p.permissionCount = i.permissions.size();
                    if (i.entryActivity != null) p.entryActivity = i.entryActivity;
                    else p.unknown.add("entryActivity");
                    p.splitDeclared = Axml.hasSplitAttrs(manifest);
                } catch (Exception e) {
                    p.problems.add("Manifest 不可解析: " + e.getMessage());
                }
            }
        } catch (Exception e) {
            p.problems.add("ZIP 结构不可读: " + e.getMessage());
        }
        if (!p.hasResources) p.unknown.add("resources.arsc");
        p.unknown.add("certDigest(由签名校验/系统解析提供)");
        p.unknown.add("dynamicFeature(未声明即未知)");
        return p;
    }

    private static String dexProblem(ZipFile z, ZipEntry e) {
        try (InputStream in = z.getInputStream(e)) {
            byte[] h = new byte[112]; int off = 0, n;
            while (off < h.length && (n = in.read(h, off, h.length - off)) > 0) off += n;
            if (off < 112) return "DEX 头不足 112 字节";
            if (!(h[0] == 'd' && h[1] == 'e' && h[2] == 'x' && h[3] == '\n'))
                return "DEX magic 不合法";
            long fileSize = u32(h, 32);
            if (e.getSize() > 0 && fileSize != e.getSize())
                return "DEX header file_size=" + fileSize + " 与条目大小 "
                    + e.getSize() + " 不一致";
            return null;
        } catch (Exception ex) { return "DEX 读取失败: " + ex.getMessage(); }
    }
    private static long u32(byte[] b, int o) {
        return (b[o] & 0xffL) | ((b[o+1] & 0xffL) << 8)
            | ((b[o+2] & 0xffL) << 16) | ((b[o+3] & 0xffL) << 24);
    }
    private static byte[] readCapped(ZipFile z, ZipEntry e, int cap)
            throws Exception {
        try (InputStream in = z.getInputStream(e)) {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[65536]; int n;
            while ((n = in.read(buf)) > 0) {
                if (bos.size() + n > cap) throw new Exception("条目超过上限 " + cap);
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        }
    }
    public static String sha256(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            byte[] buf = new byte[65536]; int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : md.digest()) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    /** 构建产物验证：不只看文件存在；旧产物（mtime 早于构建开始）拒绝。 */
    public static List<String> verifyArtifact(File apk, String expectPkg,
            long expectCode, long buildStartMs) {
        List<String> problems = new ArrayList<String>();
        if (apk == null || !apk.isFile() || apk.length() <= 0) {
            problems.add("构建产物不存在或为空"); return problems;
        }
        if (buildStartMs > 0 && apk.lastModified() < buildStartMs - 2000)
            problems.add("产物 mtime 早于本次构建开始，疑似旧 APK 冒充新产物");
        Profile p = profile(apk);
        problems.addAll(p.problems);
        if (expectPkg != null && !expectPkg.isEmpty()
                && !"unknown".equals(p.pkg) && !expectPkg.equals(p.pkg))
            problems.add("产物包名 " + p.pkg + " 与预期 " + expectPkg + " 不一致");
        if (expectCode > 0 && p.versionCode > 0 && p.versionCode != expectCode)
            problems.add("产物 versionCode " + p.versionCode
                + " 与预期 " + expectCode + " 不一致");
        return problems;
    }

    public static final class Preflight {
        public final List<String> blocks = new ArrayList<String>();
        public final List<String> warns = new ArrayList<String>();
        public String text() {
            return "安装前预检 blocks=" + blocks + " warns=" + warns;
        }
    }

    /** 安装前检查：签名兼容/minSdk/ABI/降级。签名不匹配且未授权卸载
     * 直接 block（不偷偷换签名）；授权卸载则明示清数据。 */
    public static Preflight preflight(Profile p, long installedCode,
            String installedCert, String apkCert, int deviceSdk,
            String[] deviceAbis, boolean uninstallFirst) {
        Preflight r = new Preflight();
        r.blocks.addAll(p.problems);
        if (p.minSdk > 0 && deviceSdk > 0 && p.minSdk > deviceSdk)
            r.blocks.add("minSdk " + p.minSdk + " > 设备 SDK " + deviceSdk);
        if (!p.abis.isEmpty() && deviceAbis != null && deviceAbis.length > 0) {
            boolean ok = false;
            for (String a : p.abis)
                if (Arrays.asList(deviceAbis).contains(a)) ok = true;
            if (!ok) r.blocks.add("Native ABI " + p.abis
                + " 与设备 " + Arrays.toString(deviceAbis) + " 不兼容");
        }
        if (installedCode > 0 && p.versionCode > 0
                && p.versionCode < installedCode)
            r.warns.add("降级安装：已装 versionCode=" + installedCode
                + " > 待装 " + p.versionCode + "（pm -d 允许，数据兼容未验证）");
        if (installedCert != null && !installedCert.isEmpty()
                && apkCert != null && !apkCert.isEmpty()
                && !installedCert.equalsIgnoreCase(apkCert)) {
            if (uninstallFirst)
                r.warns.add("签名与已装不一致，已授权卸载重装将清数据");
            else
                r.blocks.add("签名证书与已装不一致（已装 " + abbrev(installedCert)
                    + " 待装 " + abbrev(apkCert)
                    + "），覆盖安装必失败；未授权卸载，不偷偷换签名");
        }
        if (p.splitDeclared)
            r.warns.add("Manifest 声明 split，须按完整集合 install-multiple");
        return r;
    }
    private static String abbrev(String s) {
        return s.length() <= 12 ? s : s.substring(0, 12) + "…";
    }

    /** 冒烟计划校验：步骤须有预期+超时；未授权高危操作拒绝。
     * 只校验计划不执行；未执行结果由调用方标 NOT_TESTED。 */
    public static List<String> validateSmokePlan(String plan) {
        List<String> problems = new ArrayList<String>();
        if (plan == null || plan.trim().isEmpty()) {
            problems.add("冒烟计划为空"); return problems;
        }
        String[] banned = {"pay", "支付", "send_message", "发送消息",
            "delete", "删除数据", "publish", "发布"};
        for (String line : plan.split("\\n")) {
            String s = line.trim();
            if (s.isEmpty() || s.startsWith("#")) continue;
            String low = s.toLowerCase();
            for (String b : banned)
                if (low.contains(b)) problems.add("冒烟步骤含未授权操作: " + s);
            if (!s.contains("expect=") && !s.contains("预期"))
                problems.add("冒烟步骤缺预期结果: " + s);
            if (!s.contains("timeout=") && !s.contains("超时"))
                problems.add("冒烟步骤缺超时: " + s);
        }
        return problems;
    }
}
