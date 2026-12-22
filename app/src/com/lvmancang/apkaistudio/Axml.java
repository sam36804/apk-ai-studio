package com.lvmancang.apkaistudio;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 二进制 AndroidManifest.xml（AXML）解析与编辑。纯 Java、无 Android 依赖，Java 8 语法。
 *
 * <p>编辑策略：重建 string pool 时原有字符串索引全部不变，新字符串只追加到池末尾；
 * 删除权限只删 element chunk、不删池中字符串，避免索引漂移；未知 chunk 原样保留；
 * resource map 原样保留，只有在需要新增带 resource id 的属性名、且 map 里没有该 id 时
 * 才扩展 map（补 0 并写入该 id），否则新属性在系统侧无法被识别。</p>
 */
public class Axml {

    public static final String ANDROID_NS = "http://schemas.android.com/apk/res/android";

    // chunk 类型
    private static final int CHUNK_STRING_POOL = 0x0001;
    private static final int CHUNK_XML = 0x0003;
    private static final int CHUNK_START_NAMESPACE = 0x0100;
    private static final int CHUNK_END_NAMESPACE = 0x0101;
    private static final int CHUNK_START_ELEMENT = 0x0102;
    private static final int CHUNK_END_ELEMENT = 0x0103;
    private static final int CHUNK_RESOURCE_MAP = 0x0180;

    // Res_value dataType
    private static final int TYPE_REFERENCE = 0x01;
    private static final int TYPE_STRING = 0x03;
    private static final int TYPE_INT_DEC = 0x10;
    private static final int TYPE_INT_HEX = 0x11;
    private static final int TYPE_INT_BOOLEAN = 0x12;

    // android 属性 resource id
    private static final int RES_LABEL = 0x01010001;
    private static final int RES_NAME = 0x01010003;
    private static final int RES_EXPORTED = 0x01010010;
    private static final int RES_VERSION_CODE = 0x0101021b;
    private static final int RES_VERSION_NAME = 0x0101021c;
    private static final int RES_MAX_SDK = 0x01010271;
    private static final int RES_TARGET_ACTIVITY = 0x01010202;
    private static final int RES_VERSION_CODE_MAJOR = 0x01010576;

    private static final int NO_INDEX = -1;

    /** 组件（activity / activity-alias / service / receiver / provider）。name 为清单中原样写法（可能是 .MainActivity）。 */
    public static class Comp {
        public String name;
        public String type;
        /** 未声明 android:exported 时为 null。 */
        public Boolean exported;
        /** 组件自己的 android:label（原样；引用时形如 "@7f0a0001"），未声明为 null。 */
        public String label;
        public boolean labelIsRef;
        /** activity-alias 的 android:targetActivity，其余组件为 null。 */
        public String targetActivity;

        public Comp() {
        }

        public Comp(String name, String type, Boolean exported) {
            this.name = name;
            this.type = type;
            this.exported = exported;
        }

        public String toString() {
            return type + " " + name + " exported=" + exported;
        }
    }

    public static class Info {
        public String pkg;
        /** versionNameIsRef 为 true 时形如 "@7f0a0001"；未声明时为 null。 */
        public String versionName;
        public boolean versionNameIsRef;
        /** 未声明时为 -1。 */
        public int versionCode = -1;
        /** android:versionCodeMajor，未声明时为 -1。有效 versionCode = major<<32 | versionCode。 */
        public int versionCodeMajor = -1;
        /** labelIsRef 为 true 时 label 形如 "@7f0a0001"；未声明时为 null。 */
        public String label;
        public boolean labelIsRef;
        public List<String> permissions = new ArrayList<String>();
        /** 权限 -> android:maxSdkVersion；-1=有无上限声明（系统在任何 SDK 都应
         *  列出）；无此键=未声明该权限。仅有带上限声明时值为上限（多条取最大），
         *  设备 SDK 高于上限时系统解析不列该权限，不算缺失。 */
        public Map<String, Integer> permissionMaxSdk =
                new HashMap<String, Integer>();
        public List<Comp> components = new ArrayList<Comp>();
        public String applicationClass;
        /** uses-sdk android:minSdkVersion，未声明为 -1。 */
        public int minSdkVersion = -1;
        /** uses-sdk android:targetSdkVersion，未声明为 -1。 */
        public int targetSdkVersion = -1;
        public boolean debuggable;
        /** 未声明时按 Android 语义默认为 true。 */
        public boolean allowBackup = true;
        /** 含 MAIN + LAUNCHER 的 activity 名称（原样写法），没有则为 null。 */
        public String entryActivity;
    }

    /** 编辑参数，字段为 null 表示不改。参数严格校验：空 versionName/label、versionCode&lt;=0、
     *  versionCodeMajor&lt;0、非法权限名、exported 键空/值空都抛 IllegalArgumentException，不静默跳过。 */
    public static class Edit {
        public String versionName;
        public Integer versionCode;
        /** 设置 android:versionCodeMajor（&gt;=0）；null 表示保留原值不动。 */
        public Integer versionCodeMajor;
        /** 任意长度；原 label 为资源引用时改成字符串类型。 */
        public String label;
        public List<String> addPerms;
        public List<String> removePerms;
        /** 组件 -> exported 值。键可为原样写法（.Main）、全限定名、简单类名（Main），
         *  或带类型前缀（activity:.Main / service:com.x.S）消歧。找不到或同名多组件
         *  未带类型时抛 IllegalArgumentException，不会一并改掉同名不同类型的组件。 */
        public Map<String, Boolean> exported;
        /** 清除 manifest 根元素 split 属性（splitName/isSplitRequired/
         *  requiredSplitTypes/splitTypes/configForSplit，android 命名空间
         *  或无命名空间回退）；split 合并后单包安装必需。 */
        public boolean clearSplitAttrs;
    }

    /**
     * editWithReport 的结果：新字节 + 警告（如权限已存在未重复添加、
     * versionCodeMajor 保留、ns/resmap 已补、启动器 label 一并改）。
     * data/warnings 永不为 null（无变更时 data 为重建字节、warnings 可能为空）。
     * 调用方应优先用 editWithReport 并把 warnings 明示给用户，不要用 edit() 吞掉。
     */
    public static class EditResult {
        public byte[] data;
        public List<String> warnings = new ArrayList<String>();
        /** 输出字节与输入是否不同（string pool 重建本身也可能造成字节差异）。 */
        public boolean changed;
    }

    /** 校验 versionCodeMajor 取值（桥层传 long 时先过这里）：必须 0..Integer.MAX_VALUE。 */
    public static int checkVersionCodeMajor(long v) {
        if (v < 0) throw new IllegalArgumentException("versionCodeMajor 不能为负: " + v);
        if (v > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("versionCodeMajor 超出 int 范围: " + v);
        }
        return (int) v;
    }

    /**
     * 有效 versionCode（long）：major&lt;&lt;32 | (versionCode &amp; 0xffffffff)；
     * versionCode 与 versionCodeMajor 都未声明时返回 -1。未声明的 major 按 0 算，
     * 未声明的 versionCode 按 0 算（只要 major 已声明）。
     */
    public static long effectiveVersionCode(Info info) {
        if (info == null) throw new IllegalArgumentException("info is null");
        if (info.versionCode < 0 && info.versionCodeMajor < 0) return -1;
        long major = info.versionCodeMajor < 0 ? 0 : info.versionCodeMajor;
        long minor = info.versionCode < 0 ? 0 : (info.versionCode & 0xffffffffL);
        return (major << 32) | minor;
    }

    /** 校验 versionCode 取值（桥层传 long 时先过这里）：必须 1..Integer.MAX_VALUE。 */
    public static int checkVersionCode(long v) {
        if (v <= 0) throw new IllegalArgumentException("versionCode 必须 > 0，收到 " + v);
        if (v > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("versionCode 超出 int 范围: " + v);
        }
        return (int) v;
    }

    // ------------------------------------------------------------------ 解析

    public static Info parse(File file) throws IOException {
        return parse(readAll(file));
    }

    public static Info parse(byte[] data) {
        Doc doc = Doc.parse(data);
        Info info = new Info();
        List<Frame> stack = new ArrayList<Frame>();
        for (int i = 0; i < doc.chunks.size(); i++) {
            Chunk c = doc.chunks.get(i);
            if (c.type == CHUNK_START_ELEMENT) {
                String elem = doc.elemName(c);
                Frame f = new Frame();
                f.elem = elem;
                f.owner = nearestComp(stack);
                if ("manifest".equals(elem)) {
                    info.pkg = doc.attrString(c, "package", false);
                    Integer vc = doc.attrInt(c, "versionCode");
                    if (vc != null) info.versionCode = vc.intValue();
                    Integer vcm = doc.attrInt(c, "versionCodeMajor");
                    if (vcm != null) info.versionCodeMajor = vcm.intValue();
                    int vni = doc.findAttr(c, "versionName", true);
                    if (vni >= 0) {
                        if (doc.attrDataType(c, vni) == TYPE_REFERENCE) {
                            info.versionNameIsRef = true;
                            info.versionName = "@" + hex8(doc.attrData(c, vni));
                        } else {
                            info.versionName = doc.attrStringValue(c, vni);
                        }
                    }
                } else if ("uses-sdk".equals(elem)) {
                    Integer min = doc.attrInt(c, "minSdkVersion");
                    if (min != null) info.minSdkVersion = min.intValue();
                    Integer tgt = doc.attrInt(c, "targetSdkVersion");
                    if (tgt != null) info.targetSdkVersion = tgt.intValue();
                } else if (isPermissionElem(elem)) {
                    String p = doc.attrString(c, "name", true);
                    if (p != null) {
                        if (!info.permissions.contains(p))
                            info.permissions.add(p);
                        Integer maxSdk = doc.attrInt(c, "maxSdkVersion");
                        Integer prev = info.permissionMaxSdk.get(p);
                        if (maxSdk == null)
                            info.permissionMaxSdk.put(p, Integer.valueOf(-1));
                        else if (prev == null)
                            info.permissionMaxSdk.put(p, maxSdk);
                        else if (prev.intValue() >= 0)
                            info.permissionMaxSdk.put(p, Integer.valueOf(
                                    Math.max(prev.intValue(),
                                            maxSdk.intValue())));
                    }
                } else if ("application".equals(elem)) {
                    int ai = doc.findAttr(c, "label", true);
                    if (ai >= 0) {
                        int dt = doc.attrDataType(c, ai);
                        int dv = doc.attrData(c, ai);
                        if (dt == TYPE_REFERENCE) {
                            info.labelIsRef = true;
                            info.label = "@" + hex8(dv);
                        } else {
                            info.labelIsRef = false;
                            info.label = doc.attrStringValue(c, ai);
                        }
                    }
                    info.applicationClass = doc.attrString(c, "name", true);
                    Boolean dbg = doc.attrBool(c, "debuggable");
                    if (dbg != null) info.debuggable = dbg.booleanValue();
                    Boolean bak = doc.attrBool(c, "allowBackup");
                    if (bak != null) info.allowBackup = bak.booleanValue();
                } else if (isComponentElem(elem)) {
                    Comp comp = new Comp();
                    comp.type = elem;
                    comp.name = doc.attrString(c, "name", true);
                    comp.exported = doc.attrBool(c, "exported");
                    int li = doc.findAttr(c, "label", true);
                    if (li >= 0) {
                        if (doc.attrDataType(c, li) == TYPE_REFERENCE) {
                            comp.labelIsRef = true;
                            comp.label = "@" + hex8(doc.attrData(c, li));
                        } else {
                            comp.label = doc.attrStringValue(c, li);
                        }
                    }
                    comp.targetActivity = doc.attrString(c, "targetActivity", true);
                    if (comp.name != null) info.components.add(comp);
                    f.comp = comp;
                } else if ("intent-filter".equals(elem)) {
                    f.isIntentFilter = true;
                    // owner 必须是直接父组件，嵌套在 meta-data 等里面的
                    // intent-filter 不认作组件入口
                    if (stack.isEmpty()
                            || stack.get(stack.size() - 1).comp == null)
                        f.owner = null;
                } else if ("action".equals(elem) || "category".equals(elem)) {
                    Frame filter = nearestFilter(stack);
                    if (filter != null) {
                        String n = doc.attrString(c, "name", true);
                        if ("android.intent.action.MAIN".equals(n)) filter.hasMain = true;
                        if ("android.intent.category.LAUNCHER".equals(n)) filter.hasLauncher = true;
                    }
                }
                stack.add(f);
            } else if (c.type == CHUNK_END_ELEMENT) {
                String elem = doc.elemName(c);
                // 容错弹出：找到同名 frame 为止
                for (int s = stack.size() - 1; s >= 0; s--) {
                    if (elem.equals(stack.get(s).elem)) {
                        while (stack.size() > s) {
                            Frame f = stack.remove(stack.size() - 1);
                            if (f.isIntentFilter && f.hasMain && f.hasLauncher
                                    && f.owner != null && info.entryActivity == null
                                    && ("activity".equals(f.owner.type)
                                        || "activity-alias".equals(f.owner.type))) {
                                // service/receiver 带 MAIN/LAUNCHER 不是入口
                                info.entryActivity = f.owner.name;
                            }
                        }
                        break;
                    }
                }
            }
        }
        return info;
    }

    private static class Frame {
        String elem;
        Comp comp;
        Comp owner;
        boolean isIntentFilter;
        boolean hasMain;
        boolean hasLauncher;
    }

    private static Comp nearestComp(List<Frame> stack) {
        for (int i = stack.size() - 1; i >= 0; i--) {
            if (stack.get(i).comp != null) return stack.get(i).comp;
        }
        return null;
    }

    private static Frame nearestFilter(List<Frame> stack) {
        for (int i = stack.size() - 1; i >= 0; i--) {
            if (stack.get(i).isIntentFilter) return stack.get(i);
        }
        return null;
    }

    private static boolean isPermissionElem(String e) {
        return "uses-permission".equals(e) || "uses-permission-sdk-23".equals(e)
                || "uses-permission-sdk-m".equals(e);
    }

    private static boolean isComponentElem(String e) {
        return "activity".equals(e) || "activity-alias".equals(e) || "service".equals(e)
                || "receiver".equals(e) || "provider".equals(e);
    }

    // ------------------------------------------------------------------ 编辑

    /**
     * 返回编辑后的新字节数组（不改入参）。versionName/label 任意长度（超 UTF-8 池
     * 上限自动转 UTF-16 池）；改 label 时启动器 activity/activity-alias 自带的 label
     * 一并改（没自带 label 的靠继承 application，不新增）；addPerms 中已存在（含
     * uses-permission-sdk-23/-m 变体、含 maxSdkVersion 的声明）不重复添加；
     * removePerms 删除三种 uses-permission 变体；exported 已有属性改值、没有则新增。
     * 需要"已存在/未找到"等提示时用 editWithReport 看 warnings。
     */
    public static byte[] edit(byte[] data, Edit edit) {
        return editWithReport(data, edit).data;
    }

    /** 同 edit，额外返回 warnings（权限已存在未重复加、删除目标不存在、versionCodeMajor 保留等）。 */
    public static EditResult editWithReport(byte[] data, Edit edit) {
        if (edit == null) throw new IllegalArgumentException("edit is null");
        // 参数严格校验（桥层类型错误不要在这里被静默吞掉）
        if (edit.versionName != null && edit.versionName.trim().isEmpty()) {
            throw new IllegalArgumentException("versionName 不能为空");
        }
        if (edit.label != null && edit.label.trim().isEmpty()) {
            throw new IllegalArgumentException("label 不能为空");
        }
        if (edit.versionCode != null) checkVersionCode(edit.versionCode.longValue());
        if (edit.versionCodeMajor != null) {
            checkVersionCodeMajor(edit.versionCodeMajor.longValue());
        }
        List<String> addPerms = cleanPermList(edit.addPerms, "addPerms");
        List<String> removePerms = cleanPermList(edit.removePerms, "removePerms");
        if (edit.exported != null) {
            for (Map.Entry<String, Boolean> e : edit.exported.entrySet()) {
                if (e.getKey() == null || e.getKey().trim().isEmpty()) {
                    throw new IllegalArgumentException("exported 组件名不能为空");
                }
                if (e.getValue() == null) {
                    throw new IllegalArgumentException("exported 值不能为空: " + e.getKey());
                }
            }
        }
        Doc doc = Doc.parse(data);
        Editor ed = new Editor(doc);
        Info info = parse(data);
        boolean mayAddAndroidAttr = edit.versionName != null || edit.versionCode != null
                || edit.versionCodeMajor != null || edit.label != null
                || !addPerms.isEmpty()
                || (edit.exported != null && !edit.exported.isEmpty());
        if (mayAddAndroidAttr) ed.ensureAndroidNamespaceChunk();

        for (String perm : removePerms) {
            if (addPerms.contains(perm)) {
                ed.warnings.add("权限同时出现在 addPerms 与 removePerms，按先删后加处理: " + perm);
            }
            if (!ed.removePermission(perm)) {
                ed.warnings.add("权限不存在，未删除: " + perm);
            }
        }
        for (String perm : addPerms) {
            String existing = ed.permissionDeclaration(perm);
            if (existing != null && existing.startsWith("uses-permission ")
                    || "uses-permission".equals(existing)) {
                ed.warnings.add("权限已存在，未重复添加: " + perm + "（" + existing + "）");
            } else if (existing != null) {
                // 只有 sdk-23/-m 变体声明：API<23 不生效，不算已声明，
                // 补一条普通 uses-permission 并明示
                ed.addPermission(perm);
                ed.warnings.add("权限原只有 " + existing
                        + " 变体声明，已补普通 uses-permission: " + perm);
            } else {
                ed.addPermission(perm);
            }
        }
        if (edit.versionName != null) {
            int ci = ed.findElement("manifest");
            if (ci < 0) throw new IllegalArgumentException("no <manifest> element");
            ed.setStringAttr(ci, "versionName", RES_VERSION_NAME, edit.versionName);
        }
        if (edit.versionCode != null) {
            int ci = ed.findElement("manifest");
            if (ci < 0) throw new IllegalArgumentException("no <manifest> element");
            ed.setIntAttr(ci, "versionCode", RES_VERSION_CODE, edit.versionCode.intValue());
            if (edit.versionCodeMajor == null && info.versionCodeMajor > 0) {
                ed.warnings.add("原有 versionCodeMajor=" + info.versionCodeMajor
                        + " 已保留，有效 versionCode = major<<32 | versionCode");
            }
        }
        if (edit.versionCodeMajor != null) {
            int ci = ed.findElement("manifest");
            if (ci < 0) throw new IllegalArgumentException("no <manifest> element");
            ed.setIntAttr(ci, "versionCodeMajor", RES_VERSION_CODE_MAJOR,
                    edit.versionCodeMajor.intValue());
            if (edit.versionCode == null && info.versionCode < 0) {
                ed.warnings.add("已设置 versionCodeMajor=" + edit.versionCodeMajor
                        + "，但清单未声明 versionCode，有效 versionCode = major<<32");
            }
        }
        if (edit.label != null) {
            int ci = ed.findElement("application");
            if (ci < 0) throw new IllegalArgumentException("no <application> element for label");
            ed.setStringAttr(ci, "label", RES_LABEL, edit.label);
            // 启动器组件自带 label 时一并改；alias 无 label 时桌面显示的是
            // targetActivity 的 label，须改 target，否则桌面还是旧名。
            ed.changeLauncherLabels(edit.label, info.pkg);
        }
        if (edit.exported != null) {
            for (Map.Entry<String, Boolean> e : edit.exported.entrySet()) {
                String key = e.getKey().trim();
                List<Integer> targets = ed.findComponents(key, info.pkg);
                if (targets.isEmpty()) {
                    throw new IllegalArgumentException("component not found: " + key);
                }
                if (targets.size() > 1) {
                    StringBuilder sb = new StringBuilder("component ambiguous: ")
                            .append(key).append(" 匹配多个组件，请带类型前缀（如 activity:")
                            .append(key).append("）:");
                    for (int ci : targets) {
                        sb.append(' ').append(ed.elemName(ed.chunks.get(ci))).append(':')
                                .append(ed.attrStringOf(ed.chunks.get(ci), "name"));
                    }
                    throw new IllegalArgumentException(sb.toString());
                }
                ed.setBoolAttr(targets.get(0), "exported", RES_EXPORTED,
                        e.getValue().booleanValue());
            }
        }
        if (edit.clearSplitAttrs) {
            int ci = ed.findElement("manifest");
            if (ci < 0) throw new IllegalArgumentException("no <manifest> element");
            java.util.List<String> removed = ed.removeSplitAttrs(ci);
            int ai2 = ed.findElement("application");
            if (ai2 >= 0) for (String m : ed.removeSplitAttrs(ai2))
                if (!removed.contains(m)) removed.add(m);
            if (removed.isEmpty())
                ed.warnings.add("Manifest 未检出 split 属性，无需清除");
            else
                ed.warnings.add("已清除 Manifest split 属性: " + removed);
        }
        EditResult r = new EditResult();
        r.data = ed.build();
        r.warnings = new ArrayList<String>(ed.warnings);
        r.changed = !java.util.Arrays.equals(data, r.data);
        return r;
    }

    /** 权限名 trim + 校验：只允许字母/数字/._-，空或含空白/非法字符抛异常。 */
    private static List<String> cleanPermList(List<String> in, String field) {
        List<String> out = new ArrayList<String>();
        if (in == null) return out;
        for (String p : in) {
            if (p == null || p.trim().isEmpty()) {
                throw new IllegalArgumentException(field + " 含空权限名");
            }
            String t = p.trim();
            // 权限名须为点分标识符段（段以字母/_ 开头）：1..-x、.a、a.、
            // a..b 这类过松名字 aapt/系统不认，添加了也是假成功
            if (!t.matches("[A-Za-z_][A-Za-z0-9_-]*(\\.[A-Za-z_][A-Za-z0-9_-]*)*")) {
                throw new IllegalArgumentException(field + " 权限名非法: " + p);
            }
            if (!out.contains(t)) out.add(t);
        }
        return out;
    }

    /**
     * Manifest 根元素是否声明 split 属性（splitName/isSplitRequired/
     * requiredSplitTypes/splitTypes/configForSplit，android 命名空间）。
     * 结构化判定，不做字符串池子串匹配（同名普通字符串不误判）。
     */
    public static boolean hasSplitAttrs(byte[] data) {
        try { return hasSplitAttrsStrict(data); }
        catch (Exception e) { return false; }
    }
    /** 严格版：解析失败抛异常（verify/落盘复核用，不把损坏当无属性）。
     *  真 split 身份含无命名空间 split/configForSplit 与
     *  isFeatureSplit/isolatedSplits（manifest/application 两处）
     *  及 <uses-split> 元素。 */
    public static boolean hasSplitAttrsStrict(byte[] data) throws Exception {
        Doc doc = Doc.parse(data);
        String[] markers = {"split", "splitName", "isSplitRequired",
                "requiredSplitTypes", "splitTypes", "configForSplit",
                "isFeatureSplit", "isolatedSplits"};
        boolean seenManifest = false;
        for (Chunk c : doc.chunks) {
            if (c.type != CHUNK_START_ELEMENT) continue;
            String el = doc.elemName(c);
            if ("uses-split".equals(el)) return true;
            if (!"manifest".equals(el) && !"application".equals(el))
                continue;
            if ("manifest".equals(el)) seenManifest = true;
            for (String m : markers)
                if (doc.findAttr(c, m, true) >= 0) return true;
        }
        if (!seenManifest)
            throw new IllegalArgumentException("no <manifest> element");
        return false;
    }

    /** 某权限是否已声明（三种 uses-permission 变体都算）。 */
    public static boolean hasPermission(byte[] data, String perm) {
        if (perm == null) throw new IllegalArgumentException("perm is null");
        Editor ed = new Editor(Doc.parse(data));
        return ed.permissionDeclaration(perm.trim()) != null;
    }

    private static class Editor {
        final Doc doc;
        final List<Chunk> chunks;
        final List<String> strings;
        final Map<String, Integer> stringIndex = new HashMap<String, Integer>();
        List<Integer> resmap; // null 表示原文件无 resource map
        boolean resmapDirty;
        int androidNsIdx = NO_INDEX;
        final List<String> warnings = new ArrayList<String>();

        Editor(Doc doc) {
            this.doc = doc;
            this.chunks = new ArrayList<Chunk>();
            for (Chunk c : doc.chunks) chunks.add(new Chunk(c.type, c.bytes.clone()));
            this.strings = new ArrayList<String>(doc.pool.strings);
            for (int i = 0; i < strings.size(); i++) {
                if (!stringIndex.containsKey(strings.get(i))) stringIndex.put(strings.get(i), i);
            }
            if (doc.resmap != null) {
                resmap = new ArrayList<Integer>();
                for (int v : doc.resmap) resmap.add(v);
            }
            Integer ns = stringIndex.get(ANDROID_NS);
            if (ns != null) androidNsIdx = ns.intValue();
        }

        int intern(String s) {
            Integer i = stringIndex.get(s);
            if (i != null) return i.intValue();
            int idx = strings.size();
            strings.add(s);
            stringIndex.put(s, idx);
            return idx;
        }

        int androidNs() {
            if (androidNsIdx == NO_INDEX) androidNsIdx = intern(ANDROID_NS);
            return androidNsIdx;
        }

        /** 强制追加一条字符串（允许与已有重复），不更新 stringIndex。 */
        int appendString(String s) {
            int idx = strings.size();
            strings.add(s);
            return idx;
        }

        /**
         * 取得带 resource id 的属性名字符串索引：map 里已有该 id 且字符串吻合则复用；
         * 否则用（或追加）名字字符串并在该索引处写入 id。
         * 不覆盖已有自定义 id：名字字符串已被占用为别的 id 时追加一条同名新串单独挂 id，
         * 原条目原样保留。名字字符串被共用（同时作元素名/属性值/其它命名空间属性名等）
         * 且原 id=0 时也不把 id 挂到共用条目上（会误挂到那些共用处），而是追加同名新串
         * 挂 id，并把已有的 android/无命名空间同名属性改指向新串。
         * 原文件无 resource map 时新建 map：除需要的这一条外，把已在清单中作为
         * android 属性名使用的已知属性一并填 id，避免新 map 把原有属性"洗成"0；
         * 未作为属性名使用的同名字符串不激活。
         */
        int ensureAttrName(String name, int resId) {
            if (resmap == null) {
                resmap = new ArrayList<Integer>();
                for (int i = 0; i < strings.size(); i++) resmap.add(0);
                resmapDirty = true;
                populateResmapFromExistingAttrs();
            }
            for (int i = 0; i < resmap.size() && i < strings.size(); i++) {
                if (resmap.get(i).intValue() == resId && name.equals(strings.get(i))) return i;
            }
            Integer existing = stringIndex.get(name);
            int idx;
            if (existing != null) {
                idx = existing.intValue();
                int curId = idx < resmap.size() ? resmap.get(idx).intValue() : 0;
                if (curId != 0 && curId != resId) {
                    idx = appendString(name); // 不覆盖自定义 id，另起一条
                } else if (curId == 0 && isSharedString(idx, name)) {
                    int oldIdx = idx;
                    idx = appendString(name); // 共用串不误挂 id，另起一条
                    retargetAttrName(oldIdx, idx, name);
                }
            } else {
                idx = intern(name);
            }
            while (resmap.size() <= idx) resmap.add(0);
            if (resmap.get(idx).intValue() != resId) {
                resmap.set(idx, resId);
                resmapDirty = true;
            }
            // 同名属性可能指向池中其它同名副本（id 仍为 0/旧值）：
            // 一并改指向挂了 id 的这条，否则那些属性系统侧仍识别不了。
            retargetAttrNameCopies(idx, name);
            return idx;
        }

        /** 把 android/无命名空间同名属性（指向任一同名副本）改指向 idx。 */
        private void retargetAttrNameCopies(int idx, String name) {
            for (Chunk c : chunks) {
                if (c.type != CHUNK_START_ELEMENT || c.bytes.length < 36) continue;
                int count = u16(c.bytes, 28);
                for (int i = 0; i < count; i++) {
                    int off = attrOff(c, i);
                    if (off + 20 > c.bytes.length) break;
                    int nameIdx = (int) u32(c.bytes, off + 4);
                    if (nameIdx == idx || nameIdx < 0
                            || nameIdx >= strings.size()) continue;
                    if (!name.equals(strings.get(nameIdx))) continue;
                    int nsIdx = (int) u32(c.bytes, off);
                    boolean intended = nsIdx == NO_INDEX
                            || (nsIdx >= 0 && nsIdx < strings.size()
                                    && ANDROID_NS.equals(strings.get(nsIdx)));
                    if (intended) put32(c.bytes, off + 4, idx);
                }
            }
        }

        /**
         * 新建 resmap 时，按清单中已有的 android/无命名空间属性名填
         * 已知 id。走 ensureAttrName 而非直接写 resmap[nameIdx]：
         * 名字串被元素名/属性值等共用时不能把 id 挂到共用条目上，
         * 须拆出同名新串挂 id 并改指向（与 ensureAttrName 同规则）。
         */
        private void populateResmapFromExistingAttrs() {
            java.util.LinkedHashMap<String, Integer> known =
                    new java.util.LinkedHashMap<String, Integer>();
            for (Chunk c : chunks) {
                if (c.type != CHUNK_START_ELEMENT || c.bytes.length < 36) continue;
                int count = u16(c.bytes, 28);
                for (int i = 0; i < count; i++) {
                    int off = attrOff(c, i);
                    if (off + 20 > c.bytes.length) break;
                    int nsIdx = (int) u32(c.bytes, off);
                    boolean android = nsIdx == NO_INDEX
                            || (nsIdx >= 0 && nsIdx < strings.size()
                                    && ANDROID_NS.equals(strings.get(nsIdx)));
                    if (!android) continue;
                    int nameIdx = (int) u32(c.bytes, off + 4);
                    if (nameIdx < 0 || nameIdx >= strings.size()) continue;
                    int id = knownAttrId(strings.get(nameIdx));
                    if (id != 0) known.put(strings.get(nameIdx), id);
                }
            }
            for (Map.Entry<String, Integer> e : known.entrySet())
                ensureAttrName(e.getKey(), e.getValue().intValue());
        }

        /**
         * 字符串 idx 是否被"android 属性名"以外的用途共用：元素名、命名空间
         * prefix/uri、属性值（raw 或 typed string）、其它命名空间的同名属性、
         * CDATA 文本。任一命中即共用，id 不能挂到这条上。
         */
        private boolean isSharedString(int idx, String name) {
            for (Chunk c : chunks) {
                if (c.type == CHUNK_START_ELEMENT && c.bytes.length >= 36) {
                    if ((int) u32(c.bytes, 16) == idx) return true; // 元素 ns
                    if ((int) u32(c.bytes, 20) == idx) return true; // 元素名
                    int count = u16(c.bytes, 28);
                    for (int i = 0; i < count; i++) {
                        int off = attrOff(c, i);
                        if (off + 20 > c.bytes.length) break;
                        if ((int) u32(c.bytes, off) == idx) return true; // 属性 ns
                        int nameIdx = (int) u32(c.bytes, off + 4);
                        if (nameIdx == idx) {
                            int nsIdx = (int) u32(c.bytes, off);
                            boolean intended = nsIdx == NO_INDEX
                                    || (nsIdx >= 0 && nsIdx < strings.size()
                                            && ANDROID_NS.equals(strings.get(nsIdx)));
                            if (!intended) return true; // 其它命名空间同名属性
                        }
                        if ((int) u32(c.bytes, off + 8) == idx) return true; // rawValue
                        int dt = c.bytes[off + 15] & 0xff;
                        if (dt == TYPE_STRING && (int) u32(c.bytes, off + 16) == idx) {
                            return true; // typed string 值
                        }
                    }
                } else if (c.type == CHUNK_END_ELEMENT && c.bytes.length >= 24) {
                    if ((int) u32(c.bytes, 16) == idx) return true; // 元素 ns
                    if ((int) u32(c.bytes, 20) == idx) return true;
                } else if ((c.type == CHUNK_START_NAMESPACE
                        || c.type == CHUNK_END_NAMESPACE) && c.bytes.length >= 24) {
                    if ((int) u32(c.bytes, 16) == idx
                            || (int) u32(c.bytes, 20) == idx) return true;
                } else if (c.type == 0x0104 && c.bytes.length >= 20) { // CDATA
                    if ((int) u32(c.bytes, 16) == idx) return true;
                }
            }
            return false;
        }

        /** 把已有的 android/无命名空间同名属性从 oldIdx 改指向 newIdx（共用串拆分时）。 */
        private void retargetAttrName(int oldIdx, int newIdx, String name) {
            for (Chunk c : chunks) {
                if (c.type != CHUNK_START_ELEMENT || c.bytes.length < 36) continue;
                int count = u16(c.bytes, 28);
                for (int i = 0; i < count; i++) {
                    int off = attrOff(c, i);
                    if (off + 20 > c.bytes.length) break;
                    if ((int) u32(c.bytes, off + 4) != oldIdx) continue;
                    int nsIdx = (int) u32(c.bytes, off);
                    boolean intended = nsIdx == NO_INDEX
                            || (nsIdx >= 0 && nsIdx < strings.size()
                                    && ANDROID_NS.equals(strings.get(nsIdx)));
                    if (intended) put32(c.bytes, off + 4, newIdx);
                }
            }
        }

        /**
         * 原文件没有 android 命名空间 chunk 时补上（start 放在第一个元素前、
         * end 放在 </manifest> 后），否则新增的 android: 属性系统侧无法识别。
         * 已有指向 android URI 的 namespace chunk 则不动。
         */
        void ensureAndroidNamespaceChunk() {
            for (Chunk c : chunks) {
                if (c.type == CHUNK_START_NAMESPACE && c.bytes.length >= 24) {
                    int uri = (int) u32(c.bytes, 20);
                    if (uri >= 0 && uri < strings.size() && ANDROID_NS.equals(strings.get(uri))) {
                        androidNsIdx = uri;
                        return;
                    }
                }
            }
            int prefixIdx = intern("android");
            int uriIdx = androidNs();
            byte[] start = namespaceChunk(CHUNK_START_NAMESPACE, prefixIdx, uriIdx);
            byte[] end = namespaceChunk(CHUNK_END_NAMESPACE, prefixIdx, uriIdx);
            int firstElem = -1;
            int manifestEnd = -1;
            for (int i = 0; i < chunks.size(); i++) {
                Chunk c = chunks.get(i);
                if (c.type == CHUNK_START_ELEMENT && firstElem < 0) firstElem = i;
                if (c.type == CHUNK_END_ELEMENT && "manifest".equals(elemName(c))) {
                    manifestEnd = i;
                }
            }
            if (firstElem < 0) return; // 没有元素，无处挂命名空间，后续操作会报缺元素
            chunks.add(firstElem, new Chunk(CHUNK_START_NAMESPACE, start));
            if (manifestEnd >= firstElem) manifestEnd++;
            if (manifestEnd >= 0) {
                chunks.add(manifestEnd + 1, new Chunk(CHUNK_END_NAMESPACE, end));
            } else {
                // 无 </manifest>（畸形）：end 放在最后一个 end-namespace 之前或末尾
                int at = chunks.size();
                for (int i = chunks.size() - 1; i >= 0; i--) {
                    if (chunks.get(i).type == CHUNK_END_NAMESPACE) at = i;
                    else break;
                }
                chunks.add(at, new Chunk(CHUNK_END_NAMESPACE, end));
            }
            warnings.add("原清单缺 android 命名空间声明，已补 namespace chunk");
        }

        private byte[] namespaceChunk(int type, int prefixIdx, int uriIdx) {
            byte[] b = new byte[24];
            put16(b, 0, type);
            put16(b, 2, 16);
            put32(b, 4, b.length);
            put32(b, 8, 0);         // lineNumber
            put32(b, 12, NO_INDEX); // comment
            put32(b, 16, prefixIdx);
            put32(b, 20, uriIdx);
            return b;
        }

        /** 启动器组件（activity/activity-alias 含 MAIN+LAUNCHER intent-filter）的 chunk 下标。 */
        List<Integer> findLauncherComponents() {
            List<Integer> out = new ArrayList<Integer>();
            // 栈帧：[elemName, ownerChunkIdx, isFilter, hasMain, hasLauncher]
            List<Object[]> stack = new ArrayList<Object[]>();
            for (int i = 0; i < chunks.size(); i++) {
                Chunk c = chunks.get(i);
                if (c.type == CHUNK_START_ELEMENT) {
                    String elem = elemName(c);
                    int owner = -1;
                    for (int k = stack.size() - 1; k >= 0; k--) {
                        if ((Integer) stack.get(k)[1] >= 0) { owner = (Integer) stack.get(k)[1]; break; }
                    }
                    boolean isComp = ("activity".equals(elem) || "activity-alias".equals(elem));
                    Object[] f = new Object[]{elem, isComp ? i : owner,
                            "intent-filter".equals(elem), Boolean.FALSE, Boolean.FALSE};
                    if ("action".equals(elem) || "category".equals(elem)) {
                        String n = attrStringOf(c, "name");
                        for (int k = stack.size() - 1; k >= 0; k--) {
                            if ((Boolean) stack.get(k)[2]) {
                                if ("android.intent.action.MAIN".equals(n)) stack.get(k)[3] = Boolean.TRUE;
                                if ("android.intent.category.LAUNCHER".equals(n)) stack.get(k)[4] = Boolean.TRUE;
                                break;
                            }
                        }
                    }
                    stack.add(f);
                } else if (c.type == CHUNK_END_ELEMENT) {
                    String elem = elemName(c);
                    for (int k = stack.size() - 1; k >= 0; k--) {
                        if (elem != null && elem.equals(stack.get(k)[0])) {
                            while (stack.size() > k) {
                                Object[] f = stack.remove(stack.size() - 1);
                                if ((Boolean) f[2] && (Boolean) f[3] && (Boolean) f[4]
                                        && (Integer) f[1] >= 0
                                        && !out.contains((Integer) f[1])) {
                                    out.add((Integer) f[1]);
                                }
                            }
                            break;
                        }
                    }
                }
            }
            return out;
        }

        /**
         * 改应用名时同步启动器显示名：启动器 activity/alias 自带 label 就改它；
         * alias 无 label 时桌面显示 targetActivity 的 label，改 target 的 label；
         * 两者都无 label 时靠继承 application，不新增属性。
         */
        void changeLauncherLabels(String label, String pkg) {
            for (int li : findLauncherComponents()) {
                Chunk c = chunks.get(li);
                if (findAttrIn(c, "label") >= 0) {
                    setStringAttr(li, "label", RES_LABEL, label);
                    warnings.add("启动器组件 label 一并改为新应用名: "
                            + attrStringOf(chunks.get(li), "name"));
                } else if ("activity-alias".equals(elemName(c))) {
                    String target = attrStringOf(c, "targetActivity");
                    if (target == null) continue;
                    for (int i = 0; i < chunks.size(); i++) {
                        Chunk t = chunks.get(i);
                        if (t.type != CHUNK_START_ELEMENT
                                || !"activity".equals(elemName(t))) continue;
                        String n = attrStringOf(t, "name");
                        if (n == null || !nameMatches(n, target, pkg)) continue;
                        if (findAttrIn(t, "label") >= 0) {
                            setStringAttr(i, "label", RES_LABEL, label);
                            warnings.add("启动器 alias " + attrStringOf(c, "name")
                                    + " 无 label，已改其 targetActivity " + n
                                    + " 的 label 为新应用名");
                        }
                        break;
                    }
                }
            }
        }

        String elemName(Chunk c) {
            int idx = (int) u32(c.bytes, 20);
            return idx >= 0 && idx < strings.size() ? strings.get(idx) : null;
        }

        int findElement(String elem) {
            for (int i = 0; i < chunks.size(); i++) {
                Chunk c = chunks.get(i);
                if (c.type == CHUNK_START_ELEMENT && elem.equals(elemName(c))) return i;
            }
            return -1;
        }

        /**
         * 按类型+名字找组件。key 可带类型前缀 "activity:.Main"；
         * 名字可为原样（.Main）、全限定（com.x.Main）或简单类名（Main）。
         */
        List<Integer> findComponents(String key, String pkg) {
            String type = null;
            String name = key;
            int colon = key.indexOf(':');
            if (colon > 0 && isComponentElem(key.substring(0, colon))) {
                type = key.substring(0, colon);
                name = key.substring(colon + 1);
            }
            List<Integer> out = new ArrayList<Integer>();
            for (int i = 0; i < chunks.size(); i++) {
                Chunk c = chunks.get(i);
                if (c.type != CHUNK_START_ELEMENT || !isComponentElem(elemName(c))) continue;
                if (type != null && !type.equals(elemName(c))) continue;
                String n = attrStringOf(c, "name");
                if (n == null) continue;
                if (nameMatches(n, name, pkg)) out.add(i);
            }
            return out;
        }

        private boolean nameMatches(String compName, String key, String pkg) {
            if (compName.equals(key)) return true;
            if (resolveName(compName, pkg).equals(resolveName(key, pkg))) return true;
            // 简单类名：key 无点时与组件简单名比较（.Main / com.x.Main 的 Main）
            if (key.indexOf('.') < 0) {
                String simple = compName;
                int dot = simple.lastIndexOf('.');
                if (dot >= 0) simple = simple.substring(dot + 1);
                if (simple.equals(key)) return true;
            }
            return false;
        }

        int findAttrIn(Chunk c, String attrName) {
            return findAttr(c, attrName, strings);
        }

        String attrStringOf(Chunk c, String attrName) {
            int ai = findAttr(c, attrName, strings);
            if (ai < 0) return null;
            int off = attrOff(c, ai);
            int dt = c.bytes[off + 15] & 0xff;
            int dv = (int) u32(c.bytes, off + 16);
            if (dt == TYPE_STRING && dv >= 0 && dv < strings.size()) return strings.get(dv);
            if (dt == 0) {
                int raw = (int) u32(c.bytes, off + 8);
                if (raw >= 0 && raw < strings.size()) return strings.get(raw);
            }
            return null;
        }

        /**
         * 找可修改的 android 属性：android 命名空间同名属性，或 ns=-1 且
         * resmap id 为 0/正好是目标 id 的同名属性（可修复，见 repairAttrIdentity）。
         * ns=-1 但 resmap 挂着别的 id 的同名属性不是这个 android 属性，不命中。
         */
        int findAttrFor(Chunk c, String attrName, int resId) {
            int count = u16(c.bytes, 28);
            int fallback = -1;
            for (int i = 0; i < count; i++) {
                int off = attrOff(c, i);
                if (off + 20 > c.bytes.length) break;
                int nameIdx = (int) u32(c.bytes, off + 4);
                if (nameIdx < 0 || nameIdx >= strings.size()) continue;
                if (!attrName.equals(strings.get(nameIdx))) continue;
                int nsIdx = (int) u32(c.bytes, off);
                if (nsIdx >= 0 && nsIdx < strings.size()
                        && ANDROID_NS.equals(strings.get(nsIdx))) {
                    return i;
                }
                if (nsIdx == NO_INDEX && fallback < 0) {
                    int curId = resmap != null && nameIdx < resmap.size()
                            ? resmap.get(nameIdx).intValue() : 0;
                    if (curId == 0 || curId == resId) fallback = i;
                }
            }
            return fallback;
        }

        /**
         * 已有属性 ns=-1 或 resmap id 缺失/不对时补齐 android 命名空间与
         * resource id，否则只改值是假成功（系统侧识别不了这个 android 属性）。
         * 命名空间 chunk 由 editWithReport 的 ensureAndroidNamespaceChunk 先行补齐。
         */
        void repairAttrIdentity(Chunk c, int ai, String attrName, int resId) {
            int off = attrOff(c, ai);
            int nsIdx = (int) u32(c.bytes, off);
            int nameIdx = (int) u32(c.bytes, off + 4);
            boolean nsOk = nsIdx >= 0 && nsIdx < strings.size()
                    && ANDROID_NS.equals(strings.get(nsIdx));
            int curId = resmap != null && nameIdx >= 0 && nameIdx < resmap.size()
                    ? resmap.get(nameIdx).intValue() : 0;
            if (nsOk && curId == resId) {
                androidNsIdx = nsIdx;
                return;
            }
            int newNameIdx = ensureAttrName(attrName, resId);
            put32(c.bytes, off, androidNs());
            put32(c.bytes, off + 4, newNameIdx);
            warnings.add("属性 android:" + attrName + " 原命名空间/resmap 不完整（ns="
                    + (nsOk ? "android" : String.valueOf(nsIdx)) + ", resId=0x"
                    + Integer.toHexString(curId) + "），已补 android 命名空间与 resource id 0x"
                    + Integer.toHexString(resId));
        }

        /** 删除 manifest 根元素 split 属性，返回实际删除名清单。
         *  只删 android 命名空间（或 ns=-1 回退）同名属性，其它命名空间
         *  自定义同名属性保留。删后修正 attrCount/chunk size 与
         *  id/class/style 1-based 索引。 */
        java.util.List<String> removeSplitAttrs(int chunkIdx) {
            String[] markers = {"split", "splitName", "isSplitRequired",
                    "requiredSplitTypes", "splitTypes", "configForSplit",
                    "isFeatureSplit", "isolatedSplits"};
            java.util.List<String> removed = new ArrayList<String>();
            Chunk c = chunks.get(chunkIdx);
            for (String m : markers) {
                int ai;
                while ((ai = findAttr(c, m, strings)) >= 0) {
                    c.bytes = removeAttr(c.bytes, ai);
                    if (!removed.contains(m)) removed.add(m);
                }
            }
            return removed;
        }

        void setStringAttr(int chunkIdx, String attrName, int resId, String value) {
            Chunk c = chunks.get(chunkIdx);
            int vIdx = intern(value);
            int ai = findAttrFor(c, attrName, resId);
            if (ai >= 0) {
                repairAttrIdentity(c, ai, attrName, resId);
                int off = attrOff(c, ai);
                put32(c.bytes, off + 8, vIdx);          // rawValue
                put16(c.bytes, off + 12, 8);            // typedValue.size
                c.bytes[off + 14] = 0;                  // res0
                c.bytes[off + 15] = (byte) TYPE_STRING; // dataType
                put32(c.bytes, off + 16, vIdx);         // data
            } else {
                c.bytes = addAttrSorted(c, resId, androidNs(), ensureAttrName(attrName, resId),
                        vIdx, TYPE_STRING, vIdx);
            }
        }

        void setIntAttr(int chunkIdx, String attrName, int resId, int value) {
            Chunk c = chunks.get(chunkIdx);
            int ai = findAttrFor(c, attrName, resId);
            if (ai >= 0) {
                repairAttrIdentity(c, ai, attrName, resId);
                int off = attrOff(c, ai);
                put32(c.bytes, off + 8, NO_INDEX);
                put16(c.bytes, off + 12, 8);
                c.bytes[off + 14] = 0;
                c.bytes[off + 15] = (byte) TYPE_INT_DEC;
                put32(c.bytes, off + 16, value);
            } else {
                c.bytes = addAttrSorted(c, resId, androidNs(), ensureAttrName(attrName, resId),
                        NO_INDEX, TYPE_INT_DEC, value);
            }
        }

        void setBoolAttr(int chunkIdx, String attrName, int resId, boolean value) {
            Chunk c = chunks.get(chunkIdx);
            int ai = findAttrFor(c, attrName, resId);
            int data = value ? -1 : 0;
            if (ai >= 0) {
                repairAttrIdentity(c, ai, attrName, resId);
                int off = attrOff(c, ai);
                put32(c.bytes, off + 8, NO_INDEX);
                put16(c.bytes, off + 12, 8);
                c.bytes[off + 14] = 0;
                c.bytes[off + 15] = (byte) TYPE_INT_BOOLEAN;
                put32(c.bytes, off + 16, data);
            } else {
                c.bytes = addAttrSorted(c, resId, androidNs(), ensureAttrName(attrName, resId),
                        NO_INDEX, TYPE_INT_BOOLEAN, data);
            }
        }

        /**
         * 已声明该权限时返回声明描述（如 "uses-permission-sdk-23
         * maxSdkVersion=28"），否则 null。重复声明时优先普通
         * uses-permission：只看第一条会在"先 sdk-23 变体、后普通
         * 声明"时误判未声明而再补一条重复的普通声明。
         */
        String permissionDeclaration(String perm) {
            String variant = null;
            for (Chunk c : chunks) {
                if (c.type == CHUNK_START_ELEMENT && isPermissionElem(elemName(c))
                        && perm.equals(attrStringOf(c, "name"))) {
                    StringBuilder sb = new StringBuilder(elemName(c));
                    int ai = findAttr(c, "maxSdkVersion", strings);
                    if (ai >= 0) {
                        int off = attrOff(c, ai);
                        sb.append(" maxSdkVersion=").append((int) u32(c.bytes, off + 16));
                    }
                    if ("uses-permission".equals(elemName(c)))
                        return sb.toString();
                    if (variant == null) variant = sb.toString();
                }
            }
            return variant;
        }

        /**
         * 删除三种 uses-permission 变体的全部声明，返回是否删到。
         * 元素未闭合（找不到匹配 end element）时只删 start chunk 本身，
         * 绝不删到文件尾把后面的 application 等一起吞掉。
         */
        boolean removePermission(String perm) {
            boolean removed = false;
            int i = 0;
            while (i < chunks.size()) {
                Chunk c = chunks.get(i);
                if (c.type == CHUNK_START_ELEMENT && isPermissionElem(elemName(c))
                        && perm.equals(attrStringOf(c, "name"))) {
                    int end = matchingEnd(i);
                    if (end < 0) {
                        chunks.remove(i); // 未闭合：只删这一条
                    } else {
                        for (int j = end; j >= i; j--) chunks.remove(j);
                    }
                    removed = true;
                    // 不删池中字符串，索引不漂移；i 不前进，继续查下一条
                } else {
                    i++;
                }
            }
            return removed;
        }

        /** start element 的匹配 end 下标；未闭合（先遇到祖先的 end 或到尾）返回 -1。 */
        private int matchingEnd(int startIdx) {
            String startElem = elemName(chunks.get(startIdx));
            int depth = 0;
            for (int j = startIdx; j < chunks.size(); j++) {
                Chunk c = chunks.get(j);
                if (c.type == CHUNK_START_ELEMENT) {
                    depth++;
                } else if (c.type == CHUNK_END_ELEMENT) {
                    if (depth == 1) {
                        // 这一层 end 必须是同名元素，否则 start 未闭合（这是祖先的 end）
                        return startElem != null && startElem.equals(elemName(c)) ? j : -1;
                    }
                    depth--;
                }
            }
            return -1;
        }

        void addPermission(String perm) {
            String decl = permissionDeclaration(perm);
            if (decl != null && (decl.startsWith("uses-permission ")
                    || "uses-permission".equals(decl))) return;
            int elemIdx = intern("uses-permission");
            int permIdx = intern(perm);
            int nameIdx = ensureAttrName("name", RES_NAME);
            byte[] start = new byte[36 + 20];
            put16(start, 0, CHUNK_START_ELEMENT);
            put16(start, 2, 16);
            put32(start, 4, start.length);
            put32(start, 8, 0);            // lineNumber
            put32(start, 12, NO_INDEX);    // comment
            put32(start, 16, NO_INDEX);    // ns
            put32(start, 20, elemIdx);     // name
            put16(start, 24, 20);          // attributeStart
            put16(start, 26, 20);          // attributeSize
            put16(start, 28, 1);           // attributeCount
            // idIndex/classIndex/styleIndex = 0
            put32(start, 36, androidNs());
            put32(start, 40, nameIdx);
            put32(start, 44, permIdx);
            put16(start, 48, 8);
            start[51] = (byte) TYPE_STRING;
            put32(start, 52, permIdx);

            byte[] end = new byte[24];
            put16(end, 0, CHUNK_END_ELEMENT);
            put16(end, 2, 16);
            put32(end, 4, end.length);
            put32(end, 8, 0);
            put32(end, 12, NO_INDEX);
            put32(end, 16, NO_INDEX);
            put32(end, 20, elemIdx);

            int insertAt = findElement("application");
            if (insertAt < 0) {
                // 退到 </manifest> 之前
                for (int i = chunks.size() - 1; i >= 0; i--) {
                    if (chunks.get(i).type == CHUNK_END_ELEMENT
                            && "manifest".equals(elemName(chunks.get(i)))) { insertAt = i; break; }
                }
            }
            if (insertAt < 0) {
                insertAt = chunks.size();
                for (int i = 0; i < chunks.size(); i++) {
                    if (chunks.get(i).type == CHUNK_END_NAMESPACE) { insertAt = i; break; }
                }
            }
            chunks.add(insertAt, new Chunk(CHUNK_END_ELEMENT, end));
            chunks.add(insertAt, new Chunk(CHUNK_START_ELEMENT, start));
        }

        /**
         * 按 resource id 无符号升序插入新属性（aapt 产物即此序：已知 id 升序、
         * 无 id 属性如 package 在已知 id 之后）。id 必须无符号比较：0x80000000
         * 以上的 id 有符号比较会变负数排到最前。已有属性本身乱序时取第一个
         * 更大/无 id 的位置，尽量贴近 aapt 序。并修正 id/class/style 索引。
         */
        byte[] addAttrSorted(Chunk c, int resId, int ns, int nameIdx, int raw,
                             int dataType, int data) {
            int count = u16(c.bytes, 28);
            int insertIndex = count;
            for (int i = 0; i < count; i++) {
                int rid = attrResId(c, i);
                if (rid == 0 || Integer.compareUnsigned(rid, resId) > 0) {
                    insertIndex = i;
                    break;
                }
            }
            return addAttr(c.bytes, insertIndex, ns, nameIdx, raw, dataType, data);
        }

        /** 已有属性的 resource id：优先 resmap，无 resmap/为 0 时按已知 android 属性名推断。 */
        private int attrResId(Chunk c, int attrIndex) {
            int off = attrOff(c, attrIndex);
            int nameIdx = (int) u32(c.bytes, off + 4);
            if (resmap != null && nameIdx >= 0 && nameIdx < resmap.size()) {
                int rid = resmap.get(nameIdx).intValue();
                if (rid != 0) return rid;
            }
            if (nameIdx >= 0 && nameIdx < strings.size()) {
                int nsIdx = (int) u32(c.bytes, off);
                // package 是无命名空间、无 resource id 的属性，排序时按无 id 处理
                // （在已知 android id 之后，与 aapt 产物一致），不要推断成 android 属性。
                if (nsIdx == NO_INDEX && "package".equals(strings.get(nameIdx))) return 0;
                boolean android = nsIdx == NO_INDEX
                        || (nsIdx >= 0 && nsIdx < strings.size()
                                && ANDROID_NS.equals(strings.get(nsIdx)));
                if (android) return knownAttrId(strings.get(nameIdx));
            }
            return 0;
        }

        byte[] build() {
            // string pool 重建（索引不变、新串在末尾）；下标动态定位，防插入 chunk 后漂移
            byte[] poolBytes = doc.pool.build(strings);
            int poolIdx = -1;
            int resmapIdx = -1;
            for (int i = 0; i < chunks.size(); i++) {
                if (poolIdx < 0 && chunks.get(i).type == CHUNK_STRING_POOL) poolIdx = i;
                if (resmapIdx < 0 && chunks.get(i).type == CHUNK_RESOURCE_MAP) resmapIdx = i;
            }
            if (poolIdx < 0) throw new IllegalArgumentException("no string pool chunk");
            chunks.get(poolIdx).bytes = poolBytes;
            // resource map：未动则原样保留
            if (resmapDirty) {
                byte[] rm = new byte[8 + resmap.size() * 4];
                put16(rm, 0, CHUNK_RESOURCE_MAP);
                put16(rm, 2, 8);
                put32(rm, 4, rm.length);
                for (int i = 0; i < resmap.size(); i++) put32(rm, 8 + i * 4, resmap.get(i));
                if (resmapIdx >= 0) {
                    chunks.get(resmapIdx).bytes = rm;
                } else {
                    chunks.add(poolIdx + 1, new Chunk(CHUNK_RESOURCE_MAP, rm));
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] header = new byte[doc.headerSize];
            System.arraycopy(doc.data, 0, header, 0, doc.headerSize);
            out.write(header, 0, header.length);
            // chunk 须 4 字节对齐：大小非 4 倍数的 chunk 补零并修正
            // 其 size 字段（aapt 产物即如此），否则后续 chunk 错位、
            // 系统按对齐偏移解析会读错。尾部填充块（type=-1）原样。
            for (Chunk c : chunks) {
                byte[] bytes = c.bytes;
                if (c.type >= 0 && bytes.length >= 8
                        && (bytes.length & 3) != 0) {
                    int padded = (bytes.length + 3) & ~3;
                    byte[] nb = new byte[padded];
                    System.arraycopy(bytes, 0, nb, 0, bytes.length);
                    put32(nb, 4, padded);
                    bytes = nb;
                    c.bytes = nb;
                }
                out.write(bytes, 0, bytes.length);
            }
            byte[] result = out.toByteArray();
            put32(result, 4, result.length);
            if (doc.trailing.length > 0) {
                byte[] withTrailing = new byte[result.length + doc.trailing.length];
                System.arraycopy(result, 0, withTrailing, 0, result.length);
                System.arraycopy(doc.trailing, 0, withTrailing, result.length, doc.trailing.length);
                result = withTrailing;
            }
            return result;
        }
    }

    /**
     * 在 start element chunk 的 insertIndex 处插入一个属性，返回新 chunk 字节。
     * attributeStart 是相对 attrExt 起点（chunk+16）的偏移，正常为 20，
     * 大于 20 的填充原样保留、属性区按 16+attributeStart 定位；
     * 严格校验 attributeStart/attributeSize/属性区边界，畸形直接抛异常不硬写；
     * 插入点在 id/class/style 属性之前时同步修正其 1-based 索引。
     */
    private static byte[] addAttr(byte[] chunk, int insertIndex, int ns, int name,
                                  int raw, int dataType, int data) {
        if (chunk.length < 36) throw new IllegalArgumentException("start element chunk too short");
        int attrStart = u16(chunk, 24);
        int attrSize = u16(chunk, 26);
        int attrCount = u16(chunk, 28);
        if (attrStart < 20) {
            throw new IllegalArgumentException("bad attributeStart " + attrStart
                    + " (must be >= 20, attrExt size)");
        }
        if (16 + attrStart > chunk.length) {
            throw new IllegalArgumentException("attributeStart out of bounds: " + attrStart);
        }
        if (attrCount > 0 && attrSize < 20) {
            throw new IllegalArgumentException("bad attributeSize " + attrSize);
        }
        if (attrSize < 20) attrSize = 20;
        if (attrCount >= 0xffff) throw new IllegalArgumentException("too many attributes");
        if (16L + attrStart + (long) attrCount * attrSize > chunk.length) {
            throw new IllegalArgumentException("attribute area out of bounds");
        }
        if (insertIndex < 0 || insertIndex > attrCount) {
            throw new IllegalArgumentException("attribute insert index out of bounds: "
                    + insertIndex);
        }
        int insertPos = 16 + attrStart + insertIndex * attrSize;
        byte[] out = new byte[chunk.length + attrSize];
        System.arraycopy(chunk, 0, out, 0, insertPos);
        System.arraycopy(chunk, insertPos, out, insertPos + attrSize, chunk.length - insertPos);
        // 新属性槽先清零（attrSize>20 的尾部也不能留旧数据）
        for (int i = insertPos; i < insertPos + attrSize; i++) out[i] = 0;
        put32(out, insertPos, ns);
        put32(out, insertPos + 4, name);
        put32(out, insertPos + 8, raw);
        put16(out, insertPos + 12, 8);
        out[insertPos + 14] = 0;
        out[insertPos + 15] = (byte) dataType;
        put32(out, insertPos + 16, data);
        put16(out, 26, attrSize);
        put16(out, 28, attrCount + 1);
        // idIndex/classIndex/styleIndex（偏移 30/32/34，1-based，0=无）
        for (int f = 30; f <= 34; f += 2) {
            int idx = u16(out, f);
            if (idx > 0 && insertIndex < idx) put16(out, f, idx + 1);
        }
        put32(out, 4, out.length);
        return out;
    }

    /** 删除 start element chunk 第 removeIndex 个属性，返回新字节。
     *  严格校验属性区边界；id/class/style 索引同步修正。 */
    private static byte[] removeAttr(byte[] chunk, int removeIndex) {
        if (chunk.length < 36) throw new IllegalArgumentException("start element chunk too short");
        int attrStart = u16(chunk, 24);
        int attrSize = u16(chunk, 26);
        int attrCount = u16(chunk, 28);
        if (attrStart < 20 || 16 + attrStart > chunk.length)
            throw new IllegalArgumentException("bad attributeStart " + attrStart);
        if (attrCount <= 0 || attrSize < 20
                || 16L + attrStart + (long) attrCount * attrSize > chunk.length)
            throw new IllegalArgumentException("attribute area out of bounds");
        if (removeIndex < 0 || removeIndex >= attrCount)
            throw new IllegalArgumentException("attribute remove index out of bounds: " + removeIndex);
        int pos = 16 + attrStart + removeIndex * attrSize;
        byte[] out = new byte[chunk.length - attrSize];
        System.arraycopy(chunk, 0, out, 0, pos);
        System.arraycopy(chunk, pos + attrSize, out, pos,
                chunk.length - pos - attrSize);
        put16(out, 28, attrCount - 1);
        for (int f = 30; f <= 34; f += 2) {
            int idx = u16(out, f);
            if (idx == removeIndex + 1) put16(out, f, 0);
            else if (idx > removeIndex + 1) put16(out, f, idx - 1);
        }
        put32(out, 4, out.length);
        return out;
    }

    private static int attrOff(Chunk c, int attrIndex) {
        int attrStart = u16(c.bytes, 24);
        int attrSize = u16(c.bytes, 26);
        return 16 + attrStart + attrIndex * attrSize;
    }

    /**
     * 按属性名查找 android 属性：只认 android 命名空间，或无命名空间（ns=-1，
     * 部分工具产出的清单靠 resource map id 识别）；其它命名空间（app:/tools: 等）
     * 同名属性不回退命中，避免把自定义属性当 android 属性改掉。返回序号或 -1。
     */
    private static int findAttr(Chunk c, String attrName, List<String> strings) {
        int count = u16(c.bytes, 28);
        int fallback = -1;
        for (int i = 0; i < count; i++) {
            int off = attrOff(c, i);
            if (off + 20 > c.bytes.length) break;
            int nameIdx = (int) u32(c.bytes, off + 4);
            if (nameIdx < 0 || nameIdx >= strings.size()) continue;
            if (!attrName.equals(strings.get(nameIdx))) continue;
            int nsIdx = (int) u32(c.bytes, off);
            if (nsIdx >= 0 && nsIdx < strings.size() && ANDROID_NS.equals(strings.get(nsIdx))) {
                return i;
            }
            if (nsIdx == NO_INDEX && fallback < 0) fallback = i;
        }
        return fallback;
    }

    private static String resolveName(String name, String pkg) {
        if (name == null || pkg == null) return name == null ? "" : name;
        if (name.startsWith(".")) return pkg + name;
        if (name.indexOf('.') < 0) return pkg + "." + name;
        return name;
    }

    /** 原文件没有 resource map 时，为已知 android 属性名补 id（只填确知的）。 */
    private static int knownAttrId(String name) {
        if ("theme".equals(name)) return 0x01010000;
        if ("label".equals(name)) return 0x01010001;
        if ("icon".equals(name)) return 0x01010002;
        if ("name".equals(name)) return 0x01010003;
        if ("permission".equals(name)) return 0x01010006;
        if ("debuggable".equals(name)) return 0x0101000f;
        if ("exported".equals(name)) return 0x01010010;
        if ("process".equals(name)) return 0x01010011;
        if ("launchMode".equals(name)) return 0x0101001d;
        if ("minSdkVersion".equals(name)) return 0x0101020c;
        if ("versionCode".equals(name)) return 0x0101021b;
        if ("versionName".equals(name)) return 0x0101021c;
        if ("targetSdkVersion".equals(name)) return 0x01010270;
        if ("allowBackup".equals(name)) return 0x01010280;
        if ("maxSdkVersion".equals(name)) return RES_MAX_SDK;
        if ("targetActivity".equals(name)) return RES_TARGET_ACTIVITY;
        if ("versionCodeMajor".equals(name)) return RES_VERSION_CODE_MAJOR;
        if ("enabled".equals(name)) return 0x0101000e;
        if ("hasCode".equals(name)) return 0x0101000c;
        if ("persistent".equals(name)) return 0x0101000d;
        if ("authorities".equals(name)) return 0x01010018;
        if ("screenOrientation".equals(name)) return 0x0101001e;
        if ("configChanges".equals(name)) return 0x0101001f;
        if ("taskAffinity".equals(name)) return 0x01010012;
        if ("multiprocess".equals(name)) return 0x01010013;
        if ("grantUriPermissions".equals(name)) return 0x0101001b;
        if ("initOrder".equals(name)) return 0x0101001a;
        if ("syncable".equals(name)) return 0x01010019;
        if ("readPermission".equals(name)) return 0x01010007;
        if ("writePermission".equals(name)) return 0x01010008;
        if ("protectionLevel".equals(name)) return 0x01010009;
        if ("description".equals(name)) return 0x01010020;
        if ("backupAgent".equals(name)) return 0x01010024;
        if ("hardwareAccelerated".equals(name)) return 0x010102d3;
        if ("largeHeap".equals(name)) return 0x0101035a;
        if ("usesCleartextTraffic".equals(name)) return 0x010104ec;
        if ("networkSecurityConfig".equals(name)) return 0x01010527;
        if ("roundIcon".equals(name)) return 0x0101052c;
        if ("compileSdkVersion".equals(name)) return 0x01010572;
        if ("compileSdkVersionCodename".equals(name)) return 0x01010573;
        return 0;
    }

    // ------------------------------------------------------------------ 文档模型

    private static class Chunk {
        int type;
        byte[] bytes;

        Chunk(int type, byte[] bytes) {
            this.type = type;
            this.bytes = bytes;
        }
    }

    private static class Doc {
        byte[] data;
        int headerSize;
        List<Chunk> chunks = new ArrayList<Chunk>();
        Pool pool;
        int poolChunkIdx = -1;
        int[] resmap;
        int resmapChunkIdx = -1;
        byte[] trailing = new byte[0];

        static Doc parse(byte[] data) {
            if (data == null || data.length < 8) {
                throw new IllegalArgumentException("axml too short");
            }
            int type = u16(data, 0);
            int headerSize = u16(data, 2);
            long size = u32(data, 4);
            if (type != CHUNK_XML) {
                throw new IllegalArgumentException("not binary xml, chunk type=0x" + Integer.toHexString(type));
            }
            if (headerSize < 8 || size < headerSize) {
                throw new IllegalArgumentException("bad xml header size=" + size + " headerSize=" + headerSize);
            }
            if (size > data.length) {
                throw new IllegalArgumentException("axml truncated: declared " + size + " actual " + data.length);
            }
            Doc doc = new Doc();
            doc.data = data;
            doc.headerSize = headerSize;
            int xmlSize = (int) size;
            int off = headerSize;
            while (off + 8 <= xmlSize) {
                int ct = u16(data, off);
                int chs = u16(data, off + 2);
                long cs = u32(data, off + 4);
                if (cs < 8 || chs < 8 || cs < chs || off + cs > xmlSize) {
                    throw new IllegalArgumentException("bad chunk at " + off + " type=0x"
                            + Integer.toHexString(ct) + " size=" + cs);
                }
                byte[] bytes = new byte[(int) cs];
                System.arraycopy(data, off, bytes, 0, (int) cs);
                Chunk c = new Chunk(ct, bytes);
                int idx = doc.chunks.size();
                doc.chunks.add(c);
                if (ct == CHUNK_STRING_POOL && doc.pool == null) {
                    doc.pool = Pool.parse(bytes);
                    doc.poolChunkIdx = idx;
                } else if (ct == CHUNK_RESOURCE_MAP && doc.resmap == null) {
                    int n = (int) ((cs - 8) / 4);
                    doc.resmap = new int[n];
                    for (int i = 0; i < n; i++) doc.resmap[i] = (int) u32(bytes, 8 + i * 4);
                    doc.resmapChunkIdx = idx;
                }
                off += (int) cs;
            }
            if (off < xmlSize) {
                // 不足一个 chunk 头的尾部填充，原样保留
                byte[] pad = new byte[xmlSize - off];
                System.arraycopy(data, off, pad, 0, pad.length);
                doc.chunks.add(new Chunk(-1, pad));
            }
            if (xmlSize < data.length) {
                doc.trailing = new byte[data.length - xmlSize];
                System.arraycopy(data, xmlSize, doc.trailing, 0, doc.trailing.length);
            }
            if (doc.pool == null) throw new IllegalArgumentException("no string pool in axml");
            // 结构校验：恰好一个顶层元素、嵌套配平；同元素重复属性
            // （同 ns+同名）拒绝——只改第一处会留第二处旧值假成功
            int depth = 0;
            int roots = 0;
            java.util.List<String> elemStack = new java.util.ArrayList<String>();
            for (Chunk c : doc.chunks) {
                if (c.type == CHUNK_START_ELEMENT) {
                    if (depth == 0) roots++;
                    depth++;
                    elemStack.add(doc.elemName(c));
                    if (c.bytes.length < 36)
                        throw new IllegalArgumentException(
                                "start element chunk too short");
                    int count = u16(c.bytes, 28);
                    int attrStart0 = u16(c.bytes, 24);
                    int attrSize0 = u16(c.bytes, 26);
                    if (attrStart0 < 20 || (count > 0 && (attrSize0 < 20
                            || 16L + attrStart0 + (long) count * attrSize0
                                    > c.bytes.length)))
                        throw new IllegalArgumentException(
                                "attribute area out of bounds in element "
                                        + doc.elemName(c));
                    java.util.Set<String> seen =
                            new java.util.HashSet<String>();
                    for (int i = 0; i < count; i++) {
                        int aoff = attrOff(c, i);
                        if (aoff < 0 || aoff + 20 > c.bytes.length)
                            throw new IllegalArgumentException(
                                    "attribute area out of bounds in element "
                                    + doc.elemName(c));
                        // 按解析后的 ns URI + 属性名判重：同名不同池
                        // 副本（nameIdx 不同）也是重复属性；已知
                        // android 属性的无命名空间与 android 命名空间
                        // 写法视为同一属性，只改一处会留旧值假成功。
                        String attrName = doc.poolStr(
                                (int) u32(c.bytes, aoff + 4));
                        int nsIdx = (int) u32(c.bytes, aoff);
                        String ns = nsIdx == NO_INDEX ? ""
                                : doc.poolStr(nsIdx);
                        if (attrName != null && knownAttrId(attrName) != 0
                                && ("".equals(ns) || ANDROID_NS.equals(ns)))
                            ns = ANDROID_NS;
                        String key = ns + "/" + attrName;
                        if (!seen.add(key))
                            throw new IllegalArgumentException(
                                    "duplicate attribute in element "
                                    + doc.elemName(c) + ": " + attrName);
                    }
                } else if (c.type == CHUNK_END_ELEMENT) {
                    depth--;
                    if (depth < 0)
                        throw new IllegalArgumentException(
                                "unbalanced end element " + doc.elemName(c));
                    String open = elemStack.isEmpty() ? null
                            : elemStack.remove(elemStack.size() - 1);
                    if (open != null && !open.equals(doc.elemName(c)))
                        throw new IllegalArgumentException(
                                "mismatched element nesting: " + open
                                + " vs " + doc.elemName(c));
                }
            }
            if (roots != 1)
                throw new IllegalArgumentException(
                        "axml must have exactly one root element, found "
                        + roots);
            if (depth != 0)
                throw new IllegalArgumentException(
                        "unbalanced axml elements, depth=" + depth);
            // 校验 element chunk 基本结构
            for (Chunk c : doc.chunks) {
                if (c.type == CHUNK_START_ELEMENT) {
                    if (c.bytes.length < 36) throw new IllegalArgumentException("start element chunk too short");
                    int attrStart = u16(c.bytes, 24);
                    int attrSize = u16(c.bytes, 26);
                    int attrCount = u16(c.bytes, 28);
                    if (attrStart < 20 || 16 + attrStart > c.bytes.length) {
                        throw new IllegalArgumentException("bad attributeStart " + attrStart);
                    }
                    if (attrCount > 0 && (attrSize < 20
                            || 16L + attrStart + (long) attrCount * attrSize > c.bytes.length)) {
                        throw new IllegalArgumentException("attribute area out of bounds");
                    }
                } else if (c.type == CHUNK_END_ELEMENT && c.bytes.length < 24) {
                    throw new IllegalArgumentException("end element chunk too short");
                }
            }
            return doc;
        }

        String poolStr(int idx) {
            return idx >= 0 && idx < pool.strings.size() ? pool.strings.get(idx) : null;
        }

        String elemName(Chunk c) {
            return poolStr((int) u32(c.bytes, 20));
        }

        int findAttr(Chunk c, String attrName, boolean androidNs) {
            if (!androidNs) {
                // 无命名空间属性（如 package）：只认 ns=-1，不回退任意命名空间
                int count = u16(c.bytes, 28);
                for (int i = 0; i < count; i++) {
                    int off = attrOff(c, i);
                    String n = poolStr((int) u32(c.bytes, off + 4));
                    if (!attrName.equals(n)) continue;
                    if ((int) u32(c.bytes, off) == NO_INDEX) return i;
                }
                return -1;
            }
            return Axml.findAttr(c, attrName, pool.strings);
        }

        int attrDataType(Chunk c, int ai) {
            return c.bytes[attrOff(c, ai) + 15] & 0xff;
        }

        int attrData(Chunk c, int ai) {
            return (int) u32(c.bytes, attrOff(c, ai) + 16);
        }

        String attrStringValue(Chunk c, int ai) {
            int off = attrOff(c, ai);
            int dt = c.bytes[off + 15] & 0xff;
            int dv = (int) u32(c.bytes, off + 16);
            // typedValue 是系统实际读的值，rawValue 只是原文；
            // raw 优先会让改坏 typed 的文件自证通过
            if (dt == TYPE_STRING) return poolStr(dv);
            if (dt == TYPE_REFERENCE) return "@" + hex8(dv);
            if (dt == 0) return poolStr((int) u32(c.bytes, off + 8));
            return null;
        }

        String attrString(Chunk c, String attrName, boolean androidNs) {
            int ai = findAttr(c, attrName, androidNs);
            return ai < 0 ? null : attrStringValue(c, ai);
        }

        Integer attrInt(Chunk c, String attrName) {
            int ai = findAttr(c, attrName, true);
            if (ai < 0) return null;
            int dt = attrDataType(c, ai);
            if (dt == TYPE_INT_DEC || dt == TYPE_INT_HEX) return attrData(c, ai);
            // typed 不是整数时不拿 raw 字符串冒充（系统读 typed）
            return null;
        }

        Boolean attrBool(Chunk c, String attrName) {
            int ai = findAttr(c, attrName, true);
            if (ai < 0) return null;
            int dt = attrDataType(c, ai);
            if (dt == TYPE_INT_BOOLEAN || dt == TYPE_INT_DEC || dt == TYPE_INT_HEX) {
                return attrData(c, ai) != 0;
            }
            return null;
        }
    }

    // ------------------------------------------------------------------ String Pool

    /** ResStringPool：解析与重建（保留编码 utf8/utf16 与 styles，索引顺序不变）。 */
    static class Pool {
        List<String> strings = new ArrayList<String>();
        boolean utf8;
        int flags;
        int styleCount;
        int[] styleOffsets = new int[0];
        byte[] styleData = new byte[0];

        static Pool parse(byte[] chunk) {
            if (chunk.length < 28) throw new IllegalArgumentException("string pool chunk too short");
            int headerSize = u16(chunk, 2);
            long stringCount = u32(chunk, 8);
            long styleCount = u32(chunk, 12);
            int flags = (int) u32(chunk, 16);
            long stringsStart = u32(chunk, 20);
            long stylesStart = u32(chunk, 24);
            if (headerSize < 28) throw new IllegalArgumentException("bad string pool headerSize " + headerSize);
            if (stringCount > 0x1000000 || styleCount > 0x1000000) {
                throw new IllegalArgumentException("string pool count too large");
            }
            long offsetsEnd = (long) headerSize + (stringCount + styleCount) * 4L;
            if (offsetsEnd > chunk.length) throw new IllegalArgumentException("string pool offsets out of bounds");
            if (stringCount > 0 && (stringsStart < offsetsEnd || stringsStart > chunk.length)) {
                throw new IllegalArgumentException("string pool stringsStart out of bounds");
            }
            if (styleCount > 0 && (stylesStart <= 0 || stylesStart > chunk.length)) {
                throw new IllegalArgumentException("string pool stylesStart out of bounds");
            }
            Pool p = new Pool();
            p.utf8 = (flags & 0x100) != 0;
            p.flags = flags;
            p.styleCount = (int) styleCount;
            for (int i = 0; i < stringCount; i++) {
                long off = u32(chunk, headerSize + i * 4);
                long pos = stringsStart + off;
                if (pos < 0 || pos >= chunk.length) {
                    throw new IllegalArgumentException("string offset out of bounds index=" + i);
                }
                p.strings.add(decode(chunk, (int) pos, p.utf8));
            }
            if (styleCount > 0) {
                p.styleOffsets = new int[(int) styleCount];
                for (int i = 0; i < styleCount; i++) {
                    p.styleOffsets[i] = (int) u32(chunk, headerSize + ((int) stringCount + i) * 4);
                }
                p.styleData = new byte[chunk.length - (int) stylesStart];
                System.arraycopy(chunk, (int) stylesStart, p.styleData, 0, p.styleData.length);
            }
            return p;
        }

        byte[] build(List<String> newStrings) {
            int count = newStrings.size();
            int headerSize = 28;
            int stringsStart = headerSize + (count + styleCount) * 4;
            // UTF-8 池长度前缀上限 32767（字符数与字节数都算）：任一字符串超限时
            // 整池转 UTF-16 重建（索引顺序不变、styles 按索引引用不受影响），不截断不报错。
            boolean useUtf8 = utf8;
            if (useUtf8) {
                for (String str : newStrings) {
                    if (str.length() > 0x7fff || encodeUtf8Cesu(str).length > 0x7fff) {
                        useUtf8 = false;
                        break;
                    }
                }
            }
            byte[][] encoded = new byte[count][];
            int[] offsets = new int[count];
            long posLong = 0;
            for (int i = 0; i < count; i++) {
                if ((i & 0x3ff) == 0
                        && Thread.currentThread().isInterrupted())
                    throw new IllegalArgumentException("已取消（中断）");
                encoded[i] = encode(newStrings.get(i), useUtf8);
                if (posLong > Integer.MAX_VALUE - encoded[i].length) {
                    throw new IllegalArgumentException("string pool too large");
                }
                offsets[i] = (int) posLong;
                posLong += encoded[i].length;
            }
            int pos = (int) posLong;
            int stylesStart = 0;
            int total = stringsStart + pos;
            if (styleCount > 0) {
                stylesStart = align4(total);
                total = stylesStart + styleData.length;
            }
            total = align4(total);
            byte[] out = new byte[total];
            put16(out, 0, CHUNK_STRING_POOL);
            put16(out, 2, headerSize);
            put32(out, 4, total);
            put32(out, 8, count);
            put32(out, 12, styleCount);
            int newFlags = flags;
            if (count != strings.size()) newFlags &= ~1; // 追加字符串后不再保证排序
            if (useUtf8) newFlags |= 0x100; else newFlags &= ~0x100;
            put32(out, 16, newFlags);
            put32(out, 20, stringsStart);
            put32(out, 24, stylesStart);
            for (int i = 0; i < count; i++) put32(out, headerSize + i * 4, offsets[i]);
            for (int i = 0; i < styleCount; i++) {
                put32(out, headerSize + (count + i) * 4, styleOffsets[i]);
            }
            int p = stringsStart;
            for (int i = 0; i < count; i++) {
                System.arraycopy(encoded[i], 0, out, p, encoded[i].length);
                p += encoded[i].length;
            }
            if (styleCount > 0) {
                System.arraycopy(styleData, 0, out, stylesStart, styleData.length);
            }
            return out;
        }

        static String decode(byte[] b, int pos, boolean utf8) {
            if (utf8) {
                int[] cur = {pos};
                readLen8(b, cur); // 字符数（不强制校验）
                int byteLen = readLen8(b, cur);
                if (cur[0] + byteLen >= b.length || b[cur[0] + byteLen] != 0) {
                    throw new IllegalArgumentException("utf8 string not terminated");
                }
                return decodeUtf8(b, cur[0], byteLen);
            } else {
                if (pos + 2 > b.length) throw new IllegalArgumentException("utf16 string out of bounds");
                long len = u16(b, pos);
                pos += 2;
                if ((len & 0x8000) != 0) {
                    if (pos + 2 > b.length) throw new IllegalArgumentException("utf16 string out of bounds");
                    // 畸形长度可达约 2^31：必须用 long 算字节数，int 的 len*2
                    // 会溢出成负数绕过边界检查，再按 len 预分配 StringBuilder 直接 OOM。
                    len = ((len & 0x7fff) << 16) | u16(b, pos);
                    pos += 2;
                }
                if (len < 0 || (long) pos + len * 2 + 2 > b.length) {
                    throw new IllegalArgumentException("utf16 string out of bounds len=" + len);
                }
                int n = (int) len;
                if (u16(b, pos + n * 2) != 0) {
                    throw new IllegalArgumentException("utf16 string not terminated");
                }
                StringBuilder sb = new StringBuilder(Math.min(n, 8192));
                for (int i = 0; i < n; i++) sb.append((char) u16(b, pos + i * 2));
                return sb.toString();
            }
        }

        private static int readLen8(byte[] b, int[] cur) {
            if (cur[0] >= b.length) throw new IllegalArgumentException("utf8 length out of bounds");
            int v = b[cur[0]++] & 0xff;
            if ((v & 0x80) != 0) {
                if (cur[0] >= b.length) throw new IllegalArgumentException("utf8 length out of bounds");
                v = ((v & 0x7f) << 8) | (b[cur[0]++] & 0xff);
            }
            return v;
        }

        static byte[] encode(String s, boolean utf8) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (utf8) {
                // 池内 UTF-8 是 CESU-8：代理对逐个三字节（与 aapt2 产物一致），
                // 写标准四字节形式 Android 侧解码会出错。
                byte[] bytes = encodeUtf8Cesu(s);
                writeLen8(out, s.length());
                writeLen8(out, bytes.length);
                out.write(bytes, 0, bytes.length);
                out.write(0);
            } else {
                int len = s.length();
                if (len < 0x8000) {
                    write16(out, len);
                } else {
                    write16(out, 0x8000 | (len >> 16));
                    write16(out, len & 0xffff);
                }
                for (int i = 0; i < len; i++) write16(out, s.charAt(i));
                write16(out, 0);
            }
            return out.toByteArray();
        }

        private static void writeLen8(ByteArrayOutputStream out, int len) {
            if (len > 0x7fff) {
                throw new IllegalArgumentException("utf8 pool string too long: " + len + " (max 32767)");
            }
            if (len < 0x80) {
                out.write(len);
            } else {
                out.write(0x80 | (len >> 8));
                out.write(len & 0xff);
            }
        }

        private static void write16(ByteArrayOutputStream out, int v) {
            out.write(v & 0xff);
            out.write((v >> 8) & 0xff);
        }
    }

    // 标准 UTF-8 编解码（解码兼容 CESU-8 代理对三字节形式，编码代理对走四字节、孤代理走三字节）
    static String decodeUtf8(byte[] b, int off, int len) {
        StringBuilder sb = new StringBuilder(len);
        int i = off;
        int end = off + len;
        while (i < end) {
            int c = b[i] & 0xff;
            if (c < 0x80) {
                sb.append((char) c);
                i++;
            } else if ((c & 0xe0) == 0xc0) {
                if (i + 1 >= end) throw new IllegalArgumentException("bad utf8 sequence");
                int c2 = b[i + 1] & 0xff;
                if ((c2 & 0xc0) != 0x80) throw new IllegalArgumentException("bad utf8 continuation");
                sb.append((char) (((c & 0x1f) << 6) | (c2 & 0x3f)));
                i += 2;
            } else if ((c & 0xf0) == 0xe0) {
                if (i + 2 >= end) throw new IllegalArgumentException("bad utf8 sequence");
                int c2 = b[i + 1] & 0xff;
                int c3 = b[i + 2] & 0xff;
                if ((c2 & 0xc0) != 0x80 || (c3 & 0xc0) != 0x80) {
                    throw new IllegalArgumentException("bad utf8 continuation");
                }
                sb.append((char) (((c & 0x0f) << 12) | ((c2 & 0x3f) << 6) | (c3 & 0x3f)));
                i += 3;
            } else if ((c & 0xf8) == 0xf0) {
                if (i + 3 >= end) throw new IllegalArgumentException("bad utf8 sequence");
                int c2 = b[i + 1] & 0xff;
                int c3 = b[i + 2] & 0xff;
                int c4 = b[i + 3] & 0xff;
                if ((c2 & 0xc0) != 0x80 || (c3 & 0xc0) != 0x80 || (c4 & 0xc0) != 0x80) {
                    throw new IllegalArgumentException("bad utf8 continuation");
                }
                int cp = ((c & 0x07) << 18) | ((c2 & 0x3f) << 12) | ((c3 & 0x3f) << 6) | (c4 & 0x3f);
                if (cp >= 0x10000) {
                    cp -= 0x10000;
                    sb.append((char) (0xd800 + (cp >> 10)));
                    sb.append((char) (0xdc00 + (cp & 0x3ff)));
                } else {
                    sb.append((char) cp);
                }
                i += 4;
            } else {
                throw new IllegalArgumentException("bad utf8 lead byte 0x" + Integer.toHexString(c));
            }
        }
        return sb.toString();
    }

    static byte[] encodeUtf8(String s) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int i = 0;
        while (i < s.length()) {
            char ch = s.charAt(i);
            int cp;
            if (Character.isHighSurrogate(ch) && i + 1 < s.length()
                    && Character.isLowSurrogate(s.charAt(i + 1))) {
                cp = Character.toCodePoint(ch, s.charAt(i + 1));
                i += 2;
            } else {
                cp = ch;
                i++;
            }
            if (cp < 0x80) {
                out.write(cp);
            } else if (cp < 0x800) {
                out.write(0xc0 | (cp >> 6));
                out.write(0x80 | (cp & 0x3f));
            } else if (cp < 0x10000) {
                out.write(0xe0 | (cp >> 12));
                out.write(0x80 | ((cp >> 6) & 0x3f));
                out.write(0x80 | (cp & 0x3f));
            } else {
                out.write(0xf0 | (cp >> 18));
                out.write(0x80 | ((cp >> 12) & 0x3f));
                out.write(0x80 | ((cp >> 6) & 0x3f));
                out.write(0x80 | (cp & 0x3f));
            }
        }
        return out.toByteArray();
    }

    /**
     * CESU-8 编码：每个 UTF-16 code unit 独立编码（代理对 = 3+3 字节），池内 UTF-8 用此形式。
     * NUL 必须写 C0 80（与 MUTF-8 一致），写裸 0x00 会被当作字符串终止符截断。
     */
    static byte[] encodeUtf8Cesu(String s) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int i = 0; i < s.length(); i++) {
            int cp = s.charAt(i);
            if (cp >= 0x01 && cp < 0x80) {
                out.write(cp);
            } else if (cp < 0x800) { // 含 NUL -> C0 80
                out.write(0xc0 | (cp >> 6));
                out.write(0x80 | (cp & 0x3f));
            } else {
                out.write(0xe0 | (cp >> 12));
                out.write(0x80 | ((cp >> 6) & 0x3f));
                out.write(0x80 | (cp & 0x3f));
            }
        }
        return out.toByteArray();
    }

    // ------------------------------------------------------------------ 基础读写

    static int u16(byte[] b, int off) {
        if (off < 0 || off + 2 > b.length) throw new IllegalArgumentException("u16 out of bounds at " + off);
        return (b[off] & 0xff) | ((b[off + 1] & 0xff) << 8);
    }

    static long u32(byte[] b, int off) {
        if (off < 0 || off + 4 > b.length) throw new IllegalArgumentException("u32 out of bounds at " + off);
        return (b[off] & 0xffL) | ((b[off + 1] & 0xffL) << 8)
                | ((b[off + 2] & 0xffL) << 16) | ((b[off + 3] & 0xffL) << 24);
    }

    static void put16(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xff);
        b[off + 1] = (byte) ((v >> 8) & 0xff);
    }

    static void put32(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xff);
        b[off + 1] = (byte) ((v >> 8) & 0xff);
        b[off + 2] = (byte) ((v >> 16) & 0xff);
        b[off + 3] = (byte) ((v >> 24) & 0xff);
    }

    private static int align4(int v) {
        return (v + 3) & ~3;
    }

    private static String hex8(int v) {
        String s = Integer.toHexString(v);
        StringBuilder sb = new StringBuilder();
        for (int i = s.length(); i < 8; i++) sb.append('0');
        return sb.append(s).toString();
    }

    static byte[] readAll(File file) throws IOException {
        InputStream in = new FileInputStream(file);
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        } finally {
            in.close();
        }
    }
}
