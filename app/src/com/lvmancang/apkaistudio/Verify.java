package com.lvmancang.apkaistudio;

import java.io.File;
import java.io.RandomAccessFile;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * v2.7.2 第4步验证层（纯逻辑，桌面可测）：结构化结果档位 + 产物复检。
 *
 * <p>桥返回不再靠 OK/PARTIAL/ERROR 文本前缀判档位，而是 JSON 状态字段：
 * {@code {"status":"verified|unverified|partial|failed","statusLabel":...,
 * "message":...,"checks":[...],"warnings":[...]}}。
 * verified=成功且已验证（checks 列明验了什么、范围到哪）；
 * unverified=成功但未验证（明示没验什么）；partial=部分完成；
 * failed=失败。JS/Agent 都解析 status 字段显示档位，无 status 的旧格式
 * 一律不报 verified。</p>
 *
 * <p>本类不依赖 Android API：系统解析（getPackageArchiveInfo）由
 * MainActivity 在真机填 {@link SystemManifest} 后交这里比对；桌面测试用
 * 构造的 SystemManifest 测比对逻辑，并明示真机系统解析未验。</p>
 */
public class Verify {
    public static final String VERIFIED = "verified";
    public static final String UNVERIFIED = "unverified";
    public static final String PARTIAL = "partial";
    public static final String FAILED = "failed";

    public static String label(String status) {
        if (VERIFIED.equals(status)) return "成功且已验证";
        if (UNVERIFIED.equals(status)) return "成功但未验证";
        if (PARTIAL.equals(status)) return "PARTIAL 部分完成";
        return "失败";
    }

    public static boolean isStatus(String s) {
        return VERIFIED.equals(s) || UNVERIFIED.equals(s)
                || PARTIAL.equals(s) || FAILED.equals(s);
    }

    /** 结构化结果 JSON（手写转义，桌面无 org.json 实现也能测）。 */
    public static String result(String status, String message,
                                List<String> checks, List<String> warnings) {
        if (!isStatus(status)) status = FAILED;
        StringBuilder sb = new StringBuilder();
        sb.append("{\"status\":").append(quote(status));
        sb.append(",\"statusLabel\":").append(quote(label(status)));
        sb.append(",\"message\":").append(quote(message == null ? "" : message));
        sb.append(",\"checks\":").append(quoteArray(checks));
        sb.append(",\"warnings\":").append(quoteArray(warnings));
        sb.append('}');
        return sb.toString();
    }

    public static String verified(String message, List<String> checks) {
        return result(VERIFIED, message, checks, null);
    }

    public static String unverified(String message, List<String> checks) {
        return result(UNVERIFIED, message, checks, null);
    }

    public static String partial(String message, List<String> checks) {
        return result(PARTIAL, message, checks, null);
    }

    public static String failed(String message) {
        return result(FAILED, message, null, null);
    }

    public static String failed(String message, List<String> checks) {
        return result(FAILED, message, checks, null);
    }

    static String quote(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                default:
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        return sb.append('"').toString();
    }

    private static String quoteArray(List<String> list) {
        StringBuilder sb = new StringBuilder("[");
        if (list != null) {
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append(quote(list.get(i) == null ? "" : list.get(i)));
            }
        }
        return sb.append(']').toString();
    }

    public static List<String> list(String... items) {
        List<String> out = new ArrayList<String>();
        if (items != null) for (String s : items) if (s != null) out.add(s);
        return out;
    }

    // ---------- Manifest 目标比对（逻辑层：复读 Axml 解析结果） ----------

    /** 组件名全限定化：.Main -> pkg.Main；Main -> pkg.Main；已全限定原样。 */
    public static String fullComponentName(String pkg, String name) {
        if (name == null) return null;
        String n = name.trim();
        int colon = n.indexOf(':');
        if (colon > 0 && colon < n.length() - 1
                && n.substring(0, colon).matches("[a-z-]+"))
            n = n.substring(colon + 1); // activity:.Main 类型前缀
        if (n.startsWith(".")) return (pkg == null ? "" : pkg) + n;
        if (n.indexOf('.') < 0) return (pkg == null ? "" : pkg + ".") + n;
        return n;
    }

    /** 在 Info 组件里按原样/全限定/简单名/类型前缀找组件，找不到 null。 */
    public static Axml.Comp findComponent(Axml.Info info, String key) {
        if (info == null || key == null) return null;
        String wantFull = fullComponentName(info.pkg, key);
        String type = null;
        int colon = key.indexOf(':');
        if (colon > 0 && key.substring(0, colon).matches("[a-z-]+"))
            type = key.substring(0, colon);
        Axml.Comp found = null;
        for (Axml.Comp c : info.components) {
            if (type != null && !type.equals(c.type)) continue;
            if (wantFull != null && wantFull.equals(
                    fullComponentName(info.pkg, c.name))) {
                if (found != null) return null; // 同名多组件未消歧
                found = c;
            }
        }
        return found;
    }

    /**
     * 复读解析的 Info 与编辑目标比对，返回问题清单（空=一致）。
     * exported 指向不存在组件 = 非法 exported，算问题，绝不报已验证。
     */
    public static List<String> manifestEditProblems(Axml.Info after,
                                                    Axml.Edit ed) {
        List<String> problems = new ArrayList<String>();
        if (after == null) { problems.add("Manifest 复读解析为空"); return problems; }
        if (ed == null) return problems;
        if (ed.versionName != null && !ed.versionName.equals(after.versionName))
            problems.add("versionName 不一致：目标 " + ed.versionName
                    + "，复读 " + after.versionName);
        if (ed.versionCode != null
                && ed.versionCode.intValue() != after.versionCode)
            problems.add("versionCode 不一致：目标 " + ed.versionCode
                    + "，复读 " + after.versionCode);
        if (ed.versionCodeMajor != null
                && ed.versionCodeMajor.intValue() != after.versionCodeMajor)
            problems.add("versionCodeMajor 不一致：目标 " + ed.versionCodeMajor
                    + "，复读 " + after.versionCodeMajor);
        if (ed.label != null && !ed.label.equals(after.label))
            problems.add("应用名 label 不一致：目标 " + ed.label
                    + "，复读 " + after.label);
        if (ed.addPerms != null) for (String p : ed.addPerms)
            if (!after.permissions.contains(p))
                problems.add("权限未加上：" + p);
        if (ed.removePerms != null) for (String p : ed.removePerms)
            if (after.permissions.contains(p))
                problems.add("权限未删掉：" + p);
        if (ed.exported != null) for (Map.Entry<String, Boolean> e
                : ed.exported.entrySet()) {
            Axml.Comp c = findComponent(after, e.getKey());
            if (c == null)
                problems.add("exported 组件不存在或同名多组件未消歧（非法 exported）："
                        + e.getKey());
            else if (c.exported == null
                    || c.exported.booleanValue() != e.getValue().booleanValue())
                problems.add("exported 不一致：" + e.getKey() + " 目标 "
                        + e.getValue() + "，复读 " + c.exported);
        }
        return problems;
    }

    /** 编辑目标的人读验证项（checks 日志用）。 */
    public static List<String> manifestEditChecks(Axml.Info after,
                                                  Axml.Edit ed) {
        List<String> checks = new ArrayList<String>();
        if (ed == null) return checks;
        if (ed.versionName != null)
            checks.add("versionName=" + after.versionName + " 与目标一致");
        if (ed.versionCode != null)
            checks.add("versionCode=" + after.versionCode + " 与目标一致");
        if (ed.versionCodeMajor != null)
            checks.add("versionCodeMajor=" + after.versionCodeMajor
                    + " 与目标一致");
        if (ed.label != null)
            checks.add("应用名 label=" + after.label + " 与目标一致");
        if (ed.addPerms != null) for (String p : ed.addPerms)
            checks.add("权限已加：" + p);
        if (ed.removePerms != null) for (String p : ed.removePerms)
            checks.add("权限已删：" + p);
        if (ed.exported != null) for (Map.Entry<String, Boolean> e
                : ed.exported.entrySet())
            checks.add("exported " + e.getKey() + "=" + e.getValue()
                    + " 与目标一致");
        return checks;
    }

    // ---------- 系统解析比对（真机 getPackageArchiveInfo 填入） ----------

    /** 系统解析出的包信息（真机由 PackageInfo 填；桌面测试构造）。 */
    public static class SystemManifest {
        public String pkg;
        public String versionName;
        /** 有效 versionCode（major<<32|code），未知 -1。 */
        public long versionCode = -1;
        public String label;
        public Set<String> permissions = new HashSet<String>();
        /** 全限定组件名 -> exported。 */
        public Map<String, Boolean> exported = new HashMap<String, Boolean>();
    }

    static long effectiveVersionCode(Axml.Info info) {
        long major = info.versionCodeMajor < 0 ? 0 : info.versionCodeMajor;
        long code = info.versionCode < 0 ? 0 : info.versionCode;
        return (major << 32) | code;
    }

    /**
     * 系统解析结果与期望比对。ed 非 null 时只比编辑字段（改 Manifest 后）；
     * ed 为 null 时全比（打包产物 vs 工作区 Manifest）。问题清单空=一致。
     * label/versionName 为资源引用时系统解析值是解析后的字符串，与引用
     * 字面值不可比，跳过并由调用方在 checks 明示。
     */
    public static List<String> systemManifestProblems(SystemManifest sys,
            Axml.Info expected, Axml.Edit ed) {
        List<String> problems = new ArrayList<String>();
        if (sys == null) { problems.add("系统解析无结果"); return problems; }
        if (expected == null) { problems.add("期望 Manifest 为空"); return problems; }
        if (expected.pkg != null && !expected.pkg.equals(sys.pkg))
            problems.add("系统解析包名不一致：期望 " + expected.pkg
                    + "，系统 " + sys.pkg);
        boolean checkVn = ed == null ? !expected.versionNameIsRef
                : ed.versionName != null;
        String wantVn = ed != null && ed.versionName != null
                ? ed.versionName : expected.versionName;
        if (checkVn && wantVn != null && !wantVn.equals(sys.versionName))
            problems.add("系统解析 versionName 不一致：目标 " + wantVn
                    + "，系统 " + sys.versionName);
        boolean checkVc = ed == null
                || ed.versionCode != null || ed.versionCodeMajor != null;
        if (checkVc && sys.versionCode >= 0
                && sys.versionCode != effectiveVersionCode(expected))
            problems.add("系统解析 versionCode 不一致：目标 "
                    + effectiveVersionCode(expected) + "，系统 "
                    + sys.versionCode);
        boolean checkLabel = ed == null ? !expected.labelIsRef
                : ed.label != null;
        String wantLabel = ed != null && ed.label != null
                ? ed.label : expected.label;
        if (checkLabel && wantLabel != null && !wantLabel.equals(sys.label))
            problems.add("系统解析应用名不一致：目标 " + wantLabel
                    + "，系统 " + sys.label);
        if (ed != null) {
            if (ed.addPerms != null) for (String p : ed.addPerms)
                if (!sys.permissions.contains(p))
                    problems.add("系统解析缺权限（应已加）：" + p);
            if (ed.removePerms != null) for (String p : ed.removePerms)
                if (sys.permissions.contains(p))
                    problems.add("系统解析仍有权限（应已删）：" + p);
            if (ed.exported != null) for (Map.Entry<String, Boolean> e
                    : ed.exported.entrySet()) {
                Axml.Comp c = findComponent(expected, e.getKey());
                String full = c != null
                        ? fullComponentName(expected.pkg, c.name)
                        : fullComponentName(expected.pkg, e.getKey());
                Boolean got = sys.exported.get(full);
                if (got == null)
                    problems.add("系统解析找不到 exported 组件（非法 exported）："
                            + e.getKey());
                else if (got.booleanValue() != e.getValue().booleanValue())
                    problems.add("系统解析 exported 不一致：" + e.getKey()
                            + " 目标 " + e.getValue() + "，系统 " + got);
            }
        } else {
            for (String p : expected.permissions)
                if (!sys.permissions.contains(p))
                    problems.add("系统解析缺权限：" + p);
            for (Axml.Comp c : expected.components) {
                if (c.exported == null) continue;
                String full = fullComponentName(expected.pkg, c.name);
                Boolean got = sys.exported.get(full);
                if (got == null)
                    problems.add("系统解析找不到组件：" + c.name);
                else if (got.booleanValue() != c.exported.booleanValue())
                    problems.add("系统解析 exported 不一致：" + c.name
                            + " 期望 " + c.exported + "，系统 " + got);
            }
        }
        return problems;
    }

    // ---------- arsc 复读 / dex validate 档位 ----------

    /**
     * arsc 落盘复读比对：整串精确计数应 old 减 entries、new 增 entries
     * （old==new 时计数不变）。问题清单空=落盘确认。
     */
    public static List<String> arscRereadProblems(int beforeOld, int beforeNew,
            int afterOld, int afterNew, int entries,
            String oldS, String newS) {
        List<String> problems = new ArrayList<String>();
        if (oldS != null && oldS.equals(newS)) {
            if (afterOld != beforeOld)
                problems.add("arsc 复读计数变化：old==new 应不变，复读 "
                        + beforeOld + "->" + afterOld);
            return problems;
        }
        if (afterOld != beforeOld - entries)
            problems.add("arsc 复读旧串未按预期减少：替换前整串 " + beforeOld
                    + " 条，替换 " + entries + " 条，复读仍 " + afterOld + " 条");
        if (afterNew != beforeNew + entries)
            problems.add("arsc 复读新串未按预期增加：替换前整串 " + beforeNew
                    + " 条，替换 " + entries + " 条，复读 " + afterNew + " 条");
        return problems;
    }

    /**
     * dex 替换档位：替换后完整 validate 通过才 verified；替换前已无效、
     * 替换后仍无效 = failed 且不落盘（提示原 dex 问题，不报 OK）；
     * 替换前有效、替换后无效 = failed 不落盘。
     */
    public static String dexReplaceStatus(String beforeErr, String afterErr) {
        if (afterErr == null) return VERIFIED;
        return FAILED;
    }

    public static String dexReplaceProblem(String name, String beforeErr,
                                           String afterErr) {
        if (afterErr == null) return null;
        if (beforeErr != null)
            return name + " 原 dex 已无效（" + beforeErr + "），替换后仍无效（"
                    + afterErr + "），未落盘；先修复原 dex 再替换";
        return name + " 替换后完整 validate 失败（" + afterErr + "），未落盘";
    }

    // ---------- 启动探活 / 安装档位 ----------

    /**
     * 启动探活档位：新 pid 存活且无新崩溃=verified；崩溃且无新进程=failed；
     * 旧 pid 未变/未检出/存活但有崩溃段=partial；无启动入口=unverified
     * （装上了但探不了，不冒充已验证）。
     */
    public static String launchStatus(String pidBefore, String pidAfter,
                                      String crash, boolean hasEntry) {
        if (!hasEntry) return UNVERIFIED;
        boolean hasCrash = crash != null && !crash.isEmpty();
        boolean newAlive = pidAfter != null && !pidAfter.isEmpty()
                && !pidAfter.equals(pidBefore);
        if (hasCrash && !newAlive) return FAILED;
        if (newAlive && !hasCrash) return VERIFIED;
        return PARTIAL;
    }

    /**
     * 安装档位：安装成功 + 探活 verified = verified；探活 partial/failed
     * = partial（装上但启动未确认/崩溃）；探活 unverified（无入口）或
     * 未探活 = unverified。安装本身失败由调用方直接 failed。
     */
    public static String installStatus(String probeStatus) {
        if (VERIFIED.equals(probeStatus)) return VERIFIED;
        if (PARTIAL.equals(probeStatus) || FAILED.equals(probeStatus))
            return PARTIAL;
        return UNVERIFIED;
    }

    /** 打包档位：有问题=failed；无问题但有未检项=unverified；全检通过=verified。 */
    public static String packStatus(List<String> problems,
                                    List<String> unchecked) {
        if (problems != null && !problems.isEmpty()) return FAILED;
        if (unchecked != null && !unchecked.isEmpty()) return UNVERIFIED;
        return VERIFIED;
    }

    // ---------- 打包产物：签名校验 + zip 对齐复检 ----------

    /**
     * 签名校验（apksig ApkVerifier，桌面/真机同逻辑）：未通过或证书指纹
     * 与签名时不一致返回问题清单。expectedFingerprint 可为 null（只验通过）。
     */
    public static List<String> signatureProblems(File apk,
                                                 String expectedFingerprint) {
        List<String> problems = new ArrayList<String>();
        try {
            com.android.apksig.ApkVerifier.Result r =
                    new com.android.apksig.ApkVerifier.Builder(apk)
                            .setMinCheckedPlatformVersion(26)
                            .build().verify();
            if (!r.isVerified()) {
                problems.add("签名校验未通过：" + r.getAllErrors());
                return problems;
            }
            if (expectedFingerprint != null
                    && !expectedFingerprint.trim().isEmpty()) {
                String want = expectedFingerprint.replace(":", "")
                        .toUpperCase(Locale.US);
                boolean match = false;
                for (X509Certificate cert : r.getSignerCertificates()) {
                    MessageDigest md = MessageDigest.getInstance("SHA-256");
                    StringBuilder hex = new StringBuilder();
                    for (byte b : md.digest(cert.getEncoded()))
                        hex.append(String.format("%02X", b));
                    if (want.equals(hex.toString())) match = true;
                }
                if (!match)
                    problems.add("签名证书指纹与签名时不一致：期望 "
                            + expectedFingerprint);
            }
        } catch (Exception e) {
            problems.add("签名校验异常：" + e.getMessage());
        }
        return problems;
    }

    public static class Alignment {
        public List<String> problems = new ArrayList<String>();
        /** 没检成的项（zip64 等）：有此项不报 verified，降 unverified。 */
        public List<String> unchecked = new ArrayList<String>();
        public int checkedSo;
        public int checkedArsc;
    }

    /**
     * zip 对齐复检：STORED 的 .so 数据偏移须 4096 页对齐、
     * resources.arsc 须 4 字节对齐；被压缩（非 STORED）也算问题。
     * 解析中央目录拿本地头偏移，不整包读入内存。
     */
    public static Alignment zipAlignment(File apk) {
        Alignment out = new Alignment();
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(apk, "r");
            long len = raf.length();
            int tail = (int) Math.min(len, 65536 + 22);
            byte[] buf = new byte[tail];
            raf.seek(len - tail);
            raf.readFully(buf);
            int eocd = -1;
            for (int i = tail - 22; i >= 0; i--) {
                if (u32(buf, i) == 0x06054b50L) { eocd = i; break; }
            }
            if (eocd < 0) {
                out.problems.add("zip 对齐复检：找不到中央目录（EOCD）");
                return out;
            }
            int count = u16(buf, eocd + 10);
            long cdOff = u32(buf, eocd + 16);
            if (count == 0xffff || cdOff == 0xffffffffL) {
                out.unchecked.add("zip64 包对齐未检（中央目录为 zip64 格式）");
                return out;
            }
            long pos = cdOff;
            for (int i = 0; i < count; i++) {
                raf.seek(pos);
                byte[] head = new byte[46];
                raf.readFully(head);
                if (u32(head, 0) != 0x02014b50L) {
                    out.problems.add("zip 对齐复检：中央目录损坏 @" + pos);
                    return out;
                }
                int method = u16(head, 10);
                int nameLen = u16(head, 28);
                int extraLen = u16(head, 30);
                int commentLen = u16(head, 32);
                long localOff = u32(head, 42);
                byte[] nameBytes = new byte[nameLen];
                raf.readFully(nameBytes);
                String name = new String(nameBytes, "UTF-8");
                String lower = name.toLowerCase(Locale.US);
                boolean isSo = lower.endsWith(".so");
                boolean isArsc = name.equals("resources.arsc");
                if (isSo || isArsc) {
                    int align = isSo ? 4096 : 4;
                    if (isSo) out.checkedSo++; else out.checkedArsc++;
                    if (method != 0) {
                        out.problems.add(name + " 不是 STORED（method="
                                + method + "），无法对齐 mmap");
                    } else if (localOff == 0xffffffffL) {
                        out.unchecked.add(name + " 本地头偏移为 zip64，未检对齐");
                    } else {
                        raf.seek(localOff);
                        byte[] lh = new byte[30];
                        raf.readFully(lh);
                        if (u32(lh, 0) != 0x04034b50L) {
                            out.problems.add(name + " 本地头损坏 @" + localOff);
                        } else {
                            long dataOff = localOff + 30 + u16(lh, 26)
                                    + u16(lh, 28);
                            if (dataOff % align != 0)
                                out.problems.add(name + " 数据偏移 " + dataOff
                                        + " 未 " + align + " 字节对齐");
                        }
                    }
                }
                pos += 46 + nameLen + extraLen + commentLen;
            }
        } catch (Exception e) {
            out.problems.add("zip 对齐复检异常：" + e.getMessage());
        } finally {
            if (raf != null) try { raf.close(); } catch (Exception ignored) {}
        }
        return out;
    }

    private static int u16(byte[] d, int off) {
        return (d[off] & 0xff) | ((d[off + 1] & 0xff) << 8);
    }

    private static long u32(byte[] d, int off) {
        return (d[off] & 0xffL) | ((d[off + 1] & 0xffL) << 8)
                | ((d[off + 2] & 0xffL) << 16) | ((d[off + 3] & 0xffL) << 24);
    }
}
