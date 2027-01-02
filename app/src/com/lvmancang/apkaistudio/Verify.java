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

    /**
     * 结构化结果 JSON（手写转义，桌面无 org.json 实现也能测）。
     * 档位纪律：带 warnings 的结果不报 VERIFIED——中央降档为
     * UNVERIFIED 并在 checks 明示，调用方传错档位也兜底
     * （例行信息应放 checks，不要塞 warnings 后仍指望 verified）。
     */
    public static String result(String status, String message,
                                List<String> checks, List<String> warnings) {
        if (!isStatus(status)) status = FAILED;
        if (VERIFIED.equals(status) && warnings != null
                && !warnings.isEmpty()) {
            status = UNVERIFIED;
            checks = checks == null ? new ArrayList<String>()
                    : new ArrayList<String>(checks);
            checks.add("含 " + warnings.size()
                    + " 条 warnings，未报 verified（降档 unverified）");
        }
        StringBuilder sb = new StringBuilder();
        sb.append("{\"status\":").append(quote(status));
        sb.append(",\"statusLabel\":").append(quote(label(status)));
        sb.append(",\"message\":").append(quote(message == null ? "" : message));
        sb.append(",\"checks\":").append(quoteArray(checks));
        sb.append(",\"warnings\":").append(quoteArray(warnings));
        sb.append('}');
        return sb.toString();
    }

    /**
     * 带 signing 结构化字段的结果。mode/fallback/schemes/minSdk 全部
     * 取 SignResult 的实测值（实际签名方式、产物 ApkVerifier 实测
     * 方案、Manifest 实测 minSdk 与实际传给 apksig 的 minSdk），
     * 不按请求臆造：请求 custom 却实际 debug 时 fallback=true 并
     * 给原因；sr 缺失/字段未测时明示空值与 -1，不硬编码充数。
     */
    public static String resultSigning(String status, String message,
            List<String> checks, List<String> warnings,
            boolean requestedCustom, Packer.SignResult sr) {
        String requestedMode = requestedCustom ? "custom" : "debug";
        String mode = sr == null || sr.mode == null ? "" : sr.mode;
        boolean fallback = sr != null && (sr.fallback
                || (!mode.isEmpty() && !mode.equals(requestedMode)));
        String fallbackReason = sr == null || sr.fallbackReason == null
                ? "" : sr.fallbackReason;
        if (fallback && fallbackReason.isEmpty())
            fallbackReason = "请求 " + requestedMode + "，实际 " + mode;
        // 回退/实测缺失都不报 verified
        List<String> warns = warnings;
        if (fallback || mode.isEmpty()) {
            warns = warnings == null ? new ArrayList<String>()
                    : new ArrayList<String>(warnings);
            warns.add(fallback ? "签名方式回退：" + fallbackReason
                    : "签名方式未实测（SignResult.mode 为空）");
        }
        String base = result(status, message, checks, warns);
        StringBuilder schemes = new StringBuilder("[");
        if (sr != null && sr.schemes != null) {
            for (int i = 0; i < sr.schemes.size(); i++) {
                if (i > 0) schemes.append(',');
                schemes.append(quote(sr.schemes.get(i)));
            }
        }
        schemes.append(']');
        String signing = "{\"requestedMode\":" + quote(requestedMode)
            + ",\"mode\":" + quote(mode)
            + ",\"fallback\":" + fallback
            + ",\"fallbackReason\":" + quote(fallbackReason)
            + ",\"alias\":" + quote(sr == null || sr.alias == null ? "" : sr.alias)
            + ",\"certSha256\":" + quote(sr == null || sr.certSha256 == null ? "" : sr.certSha256)
            + ",\"certSubject\":" + quote(sr == null || sr.certSubject == null ? "" : sr.certSubject)
            + ",\"schemes\":" + schemes
            + ",\"minSdk\":" + (sr == null ? -1 : sr.minSdkVersion)
            + ",\"signingMinSdk\":" + (sr == null ? -1 : sr.signingMinSdkVersion)
            + "}";
        return base.substring(0, base.length() - 1)
            + ",\"signing\":" + signing + "}";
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

    /**
     * 给已构造的结构化结果 message 追加说明（如安装临时目录清理
     * 失败残留路径）。downgradeToPartial=true 时 verified/unverified
     * 降为 partial（清理失败不冒充完整成功）；failed/partial 档位
     * 不变。非结构化结果（旧格式文本）直接换行追加。
     */
    public static String appendNote(String resultJson, String note,
                                    boolean downgradeToPartial) {
        if (note == null || note.isEmpty()) return resultJson;
        if (resultJson == null) resultJson = "";
        String marker = "\",\"checks\":";
        int at = resultJson.indexOf(marker);
        if (!resultJson.startsWith("{\"status\":") || at < 0)
            return resultJson + "\n" + note;
        String esc = quote("\n" + note);
        String out = resultJson.substring(0, at)
                + esc.substring(1, esc.length() - 1)
                + resultJson.substring(at);
        if (downgradeToPartial) {
            out = out.replace("\"status\":\"verified\"",
                    "\"status\":\"partial\"");
            out = out.replace("\"status\":\"unverified\"",
                    "\"status\":\"partial\"");
            out = out.replace("\"statusLabel\":\"" + label(VERIFIED) + "\"",
                    "\"statusLabel\":\"" + label(PARTIAL) + "\"");
            out = out.replace("\"statusLabel\":\"" + label(UNVERIFIED) + "\"",
                    "\"statusLabel\":\"" + label(PARTIAL) + "\"");
        }
        return out;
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
                    else if (Character.isHighSurrogate(c)
                            && (i + 1 >= s.length()
                                || !Character.isLowSurrogate(s.charAt(i + 1))))
                        sb.append(String.format("\\u%04x", (int) c));
                    else if (Character.isLowSurrogate(c)
                            && (i == 0
                                || !Character.isHighSurrogate(s.charAt(i - 1))))
                        sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        return sb.append('"').toString();
    }

    static String quoteArray(List<String> list) {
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

    /**
     * 在 Info 组件里按原样/全限定/简单名/类型前缀找组件，找不到或同名
     * 多组件未消歧返回 null。与 Axml 编辑侧 nameMatches 口径一致：
     * .Main / Main / com.x.Main 等价；组件在子包（.ui.Main）时简单名
     * Main 也命中（编辑侧能改、验证侧不能误杀）；简单名命中多个不同
     * 组件（不同包/不同类型）仍判未消歧，不猜。
     */
    public static Axml.Comp findComponent(Axml.Info info, String key) {
        if (info == null || key == null) return null;
        String k = key.trim();
        String type = null;
        int colon = k.indexOf(':');
        if (colon > 0 && k.substring(0, colon).matches("[a-z-]+")) {
            type = k.substring(0, colon);
            k = k.substring(colon + 1);
        }
        String wantFull = fullComponentName(info.pkg, k);
        boolean simpleKey = k.indexOf('.') < 0;
        Axml.Comp found = null;
        for (Axml.Comp c : info.components) {
            if (type != null && !type.equals(c.type)) continue;
            boolean match = wantFull != null && wantFull.equals(
                    fullComponentName(info.pkg, c.name));
            if (!match && simpleKey && c.name != null) {
                String simple = c.name;
                int dot = simple.lastIndexOf('.');
                if (dot >= 0) simple = simple.substring(dot + 1);
                match = simple.equals(k);
            }
            if (match) {
                if (found != null) return null; // 同名多组件未消歧
                found = c;
            }
        }
        return found;
    }

    /**
     * 系统解析 exported 的 map 键：类型+全限定名。同名不同类型组件
     * （activity com.x.Foo 与 service com.x.Foo）各占一键，不互相覆盖。
     * activity-alias 在系统解析里归 activities，归一为 activity。
     */
    public static String componentKey(String type, String fullName) {
        String t = "activity-alias".equals(type) ? "activity" : type;
        return (t == null ? "" : t) + ":" + fullName;
    }

    /**
     * 打包请求目标覆盖 expected：请求传了 new_version_name/code 时，
     * 期望值取请求目标而非工作区 Manifest 现值。patch 写错/没写成时
     * 产物与请求目标不一致会被抓出，不拿工作区现值自证 verified。
     * 未传的字段保留工作区值。
     */
    public static void applyRequestedVersion(Axml.Info expected,
                                             String reqName, int reqCode) {
        if (expected == null) return;
        if (reqName != null && !reqName.trim().isEmpty()) {
            expected.versionName = reqName.trim();
            expected.versionNameIsRef = false;
        }
        if (reqCode > 0) expected.versionCode = reqCode;
    }

    /** 复读 Info 与打包请求目标比对（patch 后/产物内），空=一致。 */
    public static List<String> requestedVersionProblems(Axml.Info info,
            String reqName, int reqCode) {
        List<String> problems = new ArrayList<String>();
        if (info == null) { problems.add("Manifest 解析为空"); return problems; }
        if (reqName != null && !reqName.trim().isEmpty()
                && !reqName.trim().equals(info.versionName))
            problems.add("versionName 与请求目标不一致：请求 "
                    + reqName.trim() + "，实际 " + info.versionName);
        if (reqCode > 0 && info.versionCode != reqCode)
            problems.add("versionCode 与请求目标不一致：请求 " + reqCode
                    + "，实际 " + info.versionCode);
        return problems;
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
        /** 设备 SDK（真机填 Build.VERSION.SDK_INT）；未知 -1。
         *  maxSdkVersion 权限豁免只在已知 SDK 高于上限时生效。 */
        public int sdkInt = -1;
        /** componentKey(类型, 全限定名) -> exported（同名不同类型不碰撞）。 */
        public Map<String, Boolean> exported = new HashMap<String, Boolean>();
    }

    static long effectiveVersionCode(Axml.Info info) {
        long major = info.versionCodeMajor < 0 ? 0 : info.versionCodeMajor;
        long code = info.versionCode < 0 ? 0 : info.versionCode;
        return (major << 32) | code;
    }

    /** 该权限只有 maxSdkVersion 声明且设备 SDK 已高于上限：系统不列
     *  该权限是正常语义，不报缺失。SDK 未知时不豁免（不假装验过）。 */
    static boolean permissionExemptByMaxSdk(Axml.Info expected, String perm,
                                            SystemManifest sys) {
        if (expected == null || sys == null || sys.sdkInt < 0) return false;
        Integer max = expected.permissionMaxSdk.get(perm);
        return max != null && max.intValue() >= 0
                && sys.sdkInt > max.intValue();
    }

    /**
     * 系统隐含/拆分权限：声明根权限时系统解析（getPackageArchiveInfo）
     * 会自动补上子权限，期望清单里没有不算产物多出权限，否则含
     * WRITE_EXTERNAL_STORAGE 等常见声明的包恒 failed。仅在真机系统
     * 解析（sdkInt 已知）时豁免；产物内 Manifest 复读比对
     * （sdkInt=-1）仍精确比对，产物真多声明权限照样被抓。
     * POST_NOTIFICATIONS/FOREGROUND_SERVICE 是系统给旧 targetSdk
     * 应用自动补的，无根权限，按设备 SDK 门控。
     */
    static boolean isImpliedPermission(String extra, Axml.Info expected,
                                       SystemManifest sys) {
        if (extra == null || expected == null || sys == null
                || sys.sdkInt < 0) return false;
        List<String> has = expected.permissions;
        String p = "android.permission.";
        if (extra.equals(p + "READ_EXTERNAL_STORAGE"))
            return has.contains(p + "WRITE_EXTERNAL_STORAGE");
        if (extra.equals(p + "READ_CALL_LOG"))
            return has.contains(p + "READ_CONTACTS");
        if (extra.equals(p + "WRITE_CALL_LOG"))
            return has.contains(p + "WRITE_CONTACTS");
        if (extra.equals(p + "ACCESS_BACKGROUND_LOCATION"))
            return has.contains(p + "ACCESS_FINE_LOCATION")
                    || has.contains(p + "ACCESS_COARSE_LOCATION");
        if (extra.equals(p + "ACCESS_COARSE_LOCATION"))
            return has.contains(p + "ACCESS_FINE_LOCATION");
        if (extra.equals(p + "NEARBY_WIFI_DEVICES"))
            return has.contains(p + "ACCESS_FINE_LOCATION");
        if (extra.equals(p + "READ_MEDIA_IMAGES")
                || extra.equals(p + "READ_MEDIA_VIDEO")
                || extra.equals(p + "READ_MEDIA_AUDIO"))
            return has.contains(p + "READ_EXTERNAL_STORAGE")
                    || has.contains(p + "WRITE_EXTERNAL_STORAGE");
        if (extra.equals(p + "BLUETOOTH_CONNECT")
                || extra.equals(p + "BLUETOOTH_SCAN")
                || extra.equals(p + "BLUETOOTH_ADVERTISE"))
            return has.contains(p + "BLUETOOTH")
                    || has.contains(p + "BLUETOOTH_ADMIN");
        if (extra.equals(p + "BODY_SENSORS_BACKGROUND"))
            return has.contains(p + "BODY_SENSORS");
        if (extra.equals(p + "POST_NOTIFICATIONS"))
            return sys.sdkInt >= 33;
        if (extra.equals(p + "FOREGROUND_SERVICE"))
            return sys.sdkInt >= 28;
        return false;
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
                if (!sys.permissions.contains(p)
                        && !permissionExemptByMaxSdk(expected, p, sys))
                    problems.add("系统解析缺权限（应已加）：" + p);
            if (ed.removePerms != null) for (String p : ed.removePerms)
                // 删掉的权限被剩余根权限隐含时系统仍会补上，不算没删掉
                if (sys.permissions.contains(p)
                        && !isImpliedPermission(p, expected, sys))
                    problems.add("系统解析仍有权限（应已删）：" + p);
            if (ed.exported != null) for (Map.Entry<String, Boolean> e
                    : ed.exported.entrySet()) {
                Axml.Comp c = findComponent(expected, e.getKey());
                String full = c != null
                        ? fullComponentName(expected.pkg, c.name)
                        : fullComponentName(expected.pkg, e.getKey());
                Boolean got = c == null ? null
                        : sys.exported.get(componentKey(c.type, full));
                if (got == null)
                    problems.add("系统解析找不到 exported 组件（非法 exported）："
                            + e.getKey());
                else if (got.booleanValue() != e.getValue().booleanValue())
                    problems.add("系统解析 exported 不一致：" + e.getKey()
                            + " 目标 " + e.getValue() + "，系统 " + got);
            }
        } else {
            for (String p : expected.permissions)
                if (!sys.permissions.contains(p)
                        && !permissionExemptByMaxSdk(expected, p, sys))
                    problems.add("系统解析缺权限：" + p);
            // 多余权限也算不一致：产物里多出期望没有的权限不能报
            // verified；系统隐含/拆分补上的除外（见 isImpliedPermission）
            for (String p : sys.permissions)
                if (!expected.permissions.contains(p)
                        && !isImpliedPermission(p, expected, sys))
                    problems.add("系统解析多出权限（期望清单没有）：" + p);
            for (Axml.Comp c : expected.components) {
                if (c.exported == null) continue;
                String full = fullComponentName(expected.pkg, c.name);
                Boolean got = sys.exported.get(componentKey(c.type, full));
                if (got == null)
                    problems.add("系统解析找不到组件：" + c.name);
                else if (got.booleanValue() != c.exported.booleanValue())
                    problems.add("系统解析 exported 不一致：" + c.name
                            + " 期望 " + c.exported + "，系统 " + got);
            }
            // 多余组件（系统解析有、期望清单没有）同样不一致
            java.util.Set<String> expectedKeys = new HashSet<String>();
            for (Axml.Comp c : expected.components)
                expectedKeys.add(componentKey(c.type,
                        fullComponentName(expected.pkg, c.name)));
            for (String key : sys.exported.keySet())
                if (!expectedKeys.contains(key))
                    problems.add("系统解析多出组件（期望清单没有）：" + key);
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
     * dex 替换档位：替换后 validate（结构/排序/引用索引/校验和，不含
     * 指令与注解语义）通过才 verified；替换前已无效、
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
        return name + " 替换后 validate（结构/引用索引）失败（" + afterErr
                + "），未落盘";
    }

    // ---------- 启动探活 / 安装档位 ----------

    /**
     * 启动探活档位：新 pid 存活且确认无新崩溃=verified；观察到目标包
     * 崩溃段=failed（v9.1.3：闪退必须 FAILED，崩溃后重启出新 pid 也不
     * 降 partial）；旧 pid 未变/未检出（无崩溃证据）=partial；无启动入口
     * =unverified（装上了但探不了，不冒充已验证）。
     * crash=null 表示 logcat 取不到/不可靠（无 root 只能看本应用、
     * 超时、空输出等）：没取到日志不当无崩溃，最高 partial。
     * crash="" 才表示 logcat 已可靠取得且无新崩溃段。
     */
    public static String launchStatus(String pidBefore, String pidAfter,
                                      String crash, boolean hasEntry) {
        if (!hasEntry) return UNVERIFIED;
        if (crash == null) return PARTIAL;
        boolean hasCrash = !crash.isEmpty();
        boolean newAlive = pidAfter != null && !pidAfter.isEmpty()
                && !pidAfter.equals(pidBefore);
        if (hasCrash) return FAILED;
        if (newAlive) return VERIFIED;
        return PARTIAL;
    }

    /**
     * 安装档位：安装成功 + 探活 verified = verified；探活 failed（启动
     * 闪退）= failed（v9.1.3：安装成功不等于启动成功，闪退不得 partial
     * 当成功）；探活 partial = partial（装上但启动未确认、无崩溃证据）；
     * 探活 unverified（无入口）或未探活 = unverified。安装本身失败由
     * 调用方直接 failed。
     */
    public static String installStatus(String probeStatus) {
        if (VERIFIED.equals(probeStatus)) return VERIFIED;
        if (FAILED.equals(probeStatus)) return FAILED;
        if (PARTIAL.equals(probeStatus)) return PARTIAL;
        return UNVERIFIED;
    }

    /** 打包档位：有问题=failed；无问题但有未检项=unverified；全检通过=verified。 */
    public static String packStatus(List<String> problems,
                                    List<String> unchecked) {
        return packStatus(problems, unchecked, null);
    }

    /** 同上，另加 warnings：含 warnings 不报 verified，降 unverified。 */
    public static String packStatus(List<String> problems,
                                    List<String> unchecked,
                                    List<String> warnings) {
        if (problems != null && !problems.isEmpty()) return FAILED;
        if (unchecked != null && !unchecked.isEmpty()) return UNVERIFIED;
        if (warnings != null && !warnings.isEmpty()) return UNVERIFIED;
        return VERIFIED;
    }

    // ---------- 打包产物：签名校验 + zip 对齐复检 ----------

    /**
     * 签名校验（apksig ApkVerifier，桌面/真机同逻辑）：未通过或证书指纹
     * 与签名时不一致返回问题清单。expectedFingerprint 可为 null（只验通过）。
     */
    public static List<String> signatureProblems(File apk,
                                                 String expectedFingerprint) {
        return signatureProblems(apk, expectedFingerprint, 26);
    }

    /**
     * 同上，minCheckedPlatformVersion 取产物 Manifest 实测 minSdk
     * （&lt;=0 时按 26）：硬编码 26 会让 minSdk 更低的包按错误平台
     * 版本判方案、minSdk 更高的包漏检其平台要求。
     */
    public static List<String> signatureProblems(File apk,
            String expectedFingerprint, int minSdkVersion) {
        List<String> problems = new ArrayList<String>();
        // 重复条目与索引/解包同口径明确拒绝（P2-3）：apksig 只验
        // 中央目录签名覆盖，重复条目内容歧义它不报，须先拦。
        try {
            String dup = ZipGuard.findDuplicate(apk);
            if (dup != null) {
                problems.add(ZipGuard.duplicateError(dup));
                return problems;
            }
        } catch (Exception e) {
            problems.add("重复条目校验异常：" + e.getMessage());
            return problems;
        }
        try {
            com.android.apksig.ApkVerifier.Result r =
                    new com.android.apksig.ApkVerifier.Builder(apk)
                            .setMinCheckedPlatformVersion(
                                    minSdkVersion > 0 ? minSdkVersion : 26)
                            .build().verify();
            if (!r.isVerified()) {
                problems.add("签名校验未通过：" + r.getAllErrors());
                return problems;
            }
            if (!r.isVerifiedUsingV2Scheme()
                    && !r.isVerifiedUsingV3Scheme())
                problems.add("签名只有 v1 方案（无 v2/v3），完整性保护不足");
            if (expectedFingerprint != null
                    && !expectedFingerprint.trim().isEmpty()) {
                String want = expectedFingerprint.replace(":", "")
                        .toUpperCase(Locale.US);
                java.util.List<X509Certificate> certs =
                        r.getSignerCertificates();
                // 任一证书匹配即过是假闸门：多签名者时其余签名者未经核对。
                // 本工具单签名者签名，要求恰好一个且指纹一致。
                if (certs.size() != 1) {
                    problems.add("签名者证书数量为 " + certs.size()
                            + "（期望恰好 1 个），其余签名者未核对");
                } else {
                    MessageDigest md = MessageDigest.getInstance("SHA-256");
                    StringBuilder hex = new StringBuilder();
                    for (byte b : md.digest(certs.get(0).getEncoded()))
                        hex.append(String.format("%02X", b));
                    if (!want.equals(hex.toString()))
                        problems.add("签名证书指纹与签名时不一致：期望 "
                                + expectedFingerprint);
                }
            }
        } catch (Exception e) {
            problems.add("签名校验异常：" + e.getMessage());
        }
        return problems;
    }

    /**
     * 实测产物签名方案（ApkVerifier）：返回 ["v1","v2","v3"] 形式，
     * 校验不通过/异常返回空表（不臆造方案）。minSdkVersion&lt;=0 按 26。
     */
    public static List<String> measuredSchemes(File apk, int minSdkVersion) {
        List<String> out = new ArrayList<String>();
        try {
            com.android.apksig.ApkVerifier.Result r =
                    new com.android.apksig.ApkVerifier.Builder(apk)
                            .setMinCheckedPlatformVersion(
                                    minSdkVersion > 0 ? minSdkVersion : 26)
                            .build().verify();
            if (!r.isVerified()) return out;
            if (r.isVerifiedUsingV1Scheme()) out.add("v1");
            if (r.isVerifiedUsingV2Scheme()) out.add("v2");
            if (r.isVerifiedUsingV3Scheme()) out.add("v3");
            if (r.isVerifiedUsingV31Scheme()) out.add("v3.1");
            if (r.isVerifiedUsingV4Scheme()) out.add("v4");
        } catch (Exception ignored) {
            // 实测失败返回空表，调用方明示未测，不硬编码
        }
        return out;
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
            // EOCD 须自洽：注释长度恰好到文件尾、中央目录恰好结束在
            // EOCD 前、单磁盘。只认签名会把注释里埋的假 EOCD 当真。
            int eocd = -1;
            long eocdPos = -1;
            for (int i = tail - 22; i >= 0; i--) {
                if (u32(buf, i) != 0x06054b50L) continue;
                int commentLen = u16(buf, i + 20);
                if (i + 22 + commentLen != tail) continue;
                if (u16(buf, i + 4) != 0 || u16(buf, i + 6) != 0) continue;
                long cdSize = u32(buf, i + 12);
                long cdOff0 = u32(buf, i + 16);
                long pos0 = len - tail + i;
                boolean zip64 = u16(buf, i + 10) == 0xffff
                        || cdOff0 == 0xffffffffL || cdSize == 0xffffffffL;
                if (!zip64 && cdOff0 + cdSize != pos0) continue;
                eocd = i;
                eocdPos = pos0;
                break;
            }
            if (eocd < 0) {
                out.problems.add("zip 对齐复检：找不到自洽的中央目录（EOCD）");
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
            if (pos != eocdPos)
                out.problems.add("zip 对齐复检：中央目录结束位置 " + pos
                        + " 与 EOCD 位置 " + eocdPos + " 不一致");
            if (out.checkedArsc == 0)
                out.unchecked.add("产物无 resources.arsc，arsc 对齐未检"
                        + "（无资源包可能正常，不冒充已检）");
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
