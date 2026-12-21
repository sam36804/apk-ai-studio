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

    private static final int NO_INDEX = -1;

    /** 组件（activity / activity-alias / service / receiver / provider）。name 为清单中原样写法（可能是 .MainActivity）。 */
    public static class Comp {
        public String name;
        public String type;
        /** 未声明 android:exported 时为 null。 */
        public Boolean exported;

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
        public String versionName;
        /** 未声明时为 -1。 */
        public int versionCode = -1;
        /** labelIsRef 为 true 时 label 形如 "@7f0a0001"；未声明时为 null。 */
        public String label;
        public boolean labelIsRef;
        public List<String> permissions = new ArrayList<String>();
        public List<Comp> components = new ArrayList<Comp>();
        public String applicationClass;
        public boolean debuggable;
        /** 未声明时按 Android 语义默认为 true。 */
        public boolean allowBackup = true;
        /** 含 MAIN + LAUNCHER 的 activity 名称（原样写法），没有则为 null。 */
        public String entryActivity;
    }

    /** 编辑参数，字段为 null 表示不改。 */
    public static class Edit {
        public String versionName;
        public Integer versionCode;
        /** 任意长度；原 label 为资源引用时改成字符串类型。 */
        public String label;
        public List<String> addPerms;
        public List<String> removePerms;
        /** 组件名（原样写法或全限定名均可）-> exported 值。找不到组件抛 IllegalArgumentException。 */
        public Map<String, Boolean> exported;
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
                    info.versionName = doc.attrString(c, "versionName", true);
                } else if (isPermissionElem(elem)) {
                    String p = doc.attrString(c, "name", true);
                    if (p != null && !info.permissions.contains(p)) info.permissions.add(p);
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
                    if (comp.name != null) info.components.add(comp);
                    f.comp = comp;
                } else if ("intent-filter".equals(elem)) {
                    f.isIntentFilter = true;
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
                                    && f.owner != null && info.entryActivity == null) {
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
     * 返回编辑后的新字节数组（不改入参）。versionName/label 任意长度；
     * addPerms 中已存在的权限跳过，removePerms 中不存在的忽略；
     * exported 组件已有属性改值、没有则新增属性。
     */
    public static byte[] edit(byte[] data, Edit edit) {
        if (edit == null) throw new IllegalArgumentException("edit is null");
        Doc doc = Doc.parse(data);
        Editor ed = new Editor(doc);
        Info info = parse(data);

        if (edit.removePerms != null) {
            for (String p : edit.removePerms) {
                if (p != null) ed.removePermission(p);
            }
        }
        if (edit.addPerms != null) {
            for (String p : edit.addPerms) {
                if (p != null && p.length() > 0) ed.addPermission(p);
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
        }
        if (edit.label != null) {
            int ci = ed.findElement("application");
            if (ci < 0) throw new IllegalArgumentException("no <application> element for label");
            ed.setStringAttr(ci, "label", RES_LABEL, edit.label);
        }
        if (edit.exported != null) {
            for (Map.Entry<String, Boolean> e : edit.exported.entrySet()) {
                if (e.getKey() == null || e.getValue() == null) continue;
                List<Integer> targets = ed.findComponents(e.getKey(), info.pkg);
                if (targets.isEmpty()) {
                    throw new IllegalArgumentException("component not found: " + e.getKey());
                }
                for (int ci : targets) {
                    ed.setBoolAttr(ci, "exported", RES_EXPORTED, e.getValue().booleanValue());
                }
            }
        }
        return ed.build();
    }

    private static class Editor {
        final Doc doc;
        final List<Chunk> chunks;
        final List<String> strings;
        final Map<String, Integer> stringIndex = new HashMap<String, Integer>();
        List<Integer> resmap; // null 表示原文件无 resource map
        boolean resmapDirty;
        int androidNsIdx = NO_INDEX;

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

        /**
         * 取得带 resource id 的属性名字符串索引：map 里已有该 id 且字符串吻合则复用该索引；
         * 否则用（或追加）名字字符串，并把 map 扩展/修正到该索引处写入 id。
         */
        int ensureAttrName(String name, int resId) {
            if (resmap == null) {
                resmap = new ArrayList<Integer>();
                for (int i = 0; i < strings.size(); i++) resmap.add(knownAttrId(strings.get(i)));
                resmapDirty = true;
            }
            for (int i = 0; i < resmap.size() && i < strings.size(); i++) {
                if (resmap.get(i).intValue() == resId && name.equals(strings.get(i))) return i;
            }
            int idx = intern(name);
            while (resmap.size() <= idx) resmap.add(0);
            if (resmap.get(idx).intValue() != resId) {
                resmap.set(idx, resId);
                resmapDirty = true;
            }
            return idx;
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

        List<Integer> findComponents(String key, String pkg) {
            List<Integer> out = new ArrayList<Integer>();
            for (int i = 0; i < chunks.size(); i++) {
                Chunk c = chunks.get(i);
                if (c.type != CHUNK_START_ELEMENT || !isComponentElem(elemName(c))) continue;
                String n = attrStringOf(c, "name");
                if (n == null) continue;
                if (n.equals(key) || resolveName(n, pkg).equals(key)
                        || n.equals(resolveName(key, pkg))) {
                    out.add(i);
                }
            }
            return out;
        }

        String attrStringOf(Chunk c, String attrName) {
            int ai = findAttr(c, attrName, strings);
            if (ai < 0) return null;
            int off = attrOff(c, ai);
            int raw = (int) u32(c.bytes, off + 8);
            if (raw >= 0 && raw < strings.size()) return strings.get(raw);
            int dt = c.bytes[off + 15] & 0xff;
            int dv = (int) u32(c.bytes, off + 16);
            if (dt == TYPE_STRING && dv >= 0 && dv < strings.size()) return strings.get(dv);
            return null;
        }

        void setStringAttr(int chunkIdx, String attrName, int resId, String value) {
            Chunk c = chunks.get(chunkIdx);
            int vIdx = intern(value);
            int ai = findAttr(c, attrName, strings);
            if (ai >= 0) {
                int off = attrOff(c, ai);
                put32(c.bytes, off + 8, vIdx);          // rawValue
                put16(c.bytes, off + 12, 8);            // typedValue.size
                c.bytes[off + 14] = 0;                  // res0
                c.bytes[off + 15] = (byte) TYPE_STRING; // dataType
                put32(c.bytes, off + 16, vIdx);         // data
            } else {
                c.bytes = addAttr(c.bytes, androidNs(), ensureAttrName(attrName, resId),
                        vIdx, TYPE_STRING, vIdx);
            }
        }

        void setIntAttr(int chunkIdx, String attrName, int resId, int value) {
            Chunk c = chunks.get(chunkIdx);
            int ai = findAttr(c, attrName, strings);
            if (ai >= 0) {
                int off = attrOff(c, ai);
                put32(c.bytes, off + 8, NO_INDEX);
                put16(c.bytes, off + 12, 8);
                c.bytes[off + 14] = 0;
                c.bytes[off + 15] = (byte) TYPE_INT_DEC;
                put32(c.bytes, off + 16, value);
            } else {
                c.bytes = addAttr(c.bytes, androidNs(), ensureAttrName(attrName, resId),
                        NO_INDEX, TYPE_INT_DEC, value);
            }
        }

        void setBoolAttr(int chunkIdx, String attrName, int resId, boolean value) {
            Chunk c = chunks.get(chunkIdx);
            int ai = findAttr(c, attrName, strings);
            int data = value ? -1 : 0;
            if (ai >= 0) {
                int off = attrOff(c, ai);
                put32(c.bytes, off + 8, NO_INDEX);
                put16(c.bytes, off + 12, 8);
                c.bytes[off + 14] = 0;
                c.bytes[off + 15] = (byte) TYPE_INT_BOOLEAN;
                put32(c.bytes, off + 16, data);
            } else {
                c.bytes = addAttr(c.bytes, androidNs(), ensureAttrName(attrName, resId),
                        NO_INDEX, TYPE_INT_BOOLEAN, data);
            }
        }

        boolean hasPermission(String perm) {
            for (Chunk c : chunks) {
                if (c.type == CHUNK_START_ELEMENT && "uses-permission".equals(elemName(c))
                        && perm.equals(attrStringOf(c, "name"))) return true;
            }
            return false;
        }

        void removePermission(String perm) {
            int i = 0;
            while (i < chunks.size()) {
                Chunk c = chunks.get(i);
                if (c.type == CHUNK_START_ELEMENT && "uses-permission".equals(elemName(c))
                        && perm.equals(attrStringOf(c, "name"))) {
                    int depth = 0;
                    int end = i;
                    for (int j = i; j < chunks.size(); j++) {
                        int t = chunks.get(j).type;
                        if (t == CHUNK_START_ELEMENT) depth++;
                        else if (t == CHUNK_END_ELEMENT) {
                            depth--;
                            if (depth == 0) { end = j; break; }
                        }
                        end = j;
                    }
                    for (int j = end; j >= i; j--) chunks.remove(j);
                    // 不删池中字符串，索引不漂移
                } else {
                    i++;
                }
            }
        }

        void addPermission(String perm) {
            if (hasPermission(perm)) return;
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

        byte[] build() {
            // string pool 重建（索引不变、新串在末尾）
            byte[] poolBytes = doc.pool.build(strings);
            chunks.get(doc.poolChunkIdx).bytes = poolBytes;
            // resource map：未动则原样保留
            if (resmapDirty) {
                byte[] rm = new byte[8 + resmap.size() * 4];
                put16(rm, 0, CHUNK_RESOURCE_MAP);
                put16(rm, 2, 8);
                put32(rm, 4, rm.length);
                for (int i = 0; i < resmap.size(); i++) put32(rm, 8 + i * 4, resmap.get(i));
                if (doc.resmapChunkIdx >= 0) {
                    chunks.get(doc.resmapChunkIdx).bytes = rm;
                } else {
                    chunks.add(doc.poolChunkIdx + 1, new Chunk(CHUNK_RESOURCE_MAP, rm));
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] header = new byte[doc.headerSize];
            System.arraycopy(doc.data, 0, header, 0, doc.headerSize);
            out.write(header, 0, header.length);
            for (Chunk c : chunks) out.write(c.bytes, 0, c.bytes.length);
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

    /** 在 start element chunk 末尾追加一个属性，返回新 chunk 字节。 */
    private static byte[] addAttr(byte[] chunk, int ns, int name, int raw, int dataType, int data) {
        int attrStart = u16(chunk, 24);
        int attrSize = u16(chunk, 26);
        int attrCount = u16(chunk, 28);
        if (attrSize < 20) attrSize = 20;
        if (attrCount >= 0xffff) throw new IllegalArgumentException("too many attributes");
        int insertPos = 16 + attrStart + attrCount * attrSize;
        if (insertPos > chunk.length) throw new IllegalArgumentException("attribute area out of bounds");
        byte[] out = new byte[chunk.length + attrSize];
        System.arraycopy(chunk, 0, out, 0, insertPos);
        System.arraycopy(chunk, insertPos, out, insertPos + attrSize, chunk.length - insertPos);
        put32(out, insertPos, ns);
        put32(out, insertPos + 4, name);
        put32(out, insertPos + 8, raw);
        put16(out, insertPos + 12, 8);
        out[insertPos + 14] = 0;
        out[insertPos + 15] = (byte) dataType;
        put32(out, insertPos + 16, data);
        put16(out, 26, attrSize);
        put16(out, 28, attrCount + 1);
        put32(out, 4, out.length);
        return out;
    }

    private static int attrOff(Chunk c, int attrIndex) {
        int attrStart = u16(c.bytes, 24);
        int attrSize = u16(c.bytes, 26);
        return 16 + attrStart + attrIndex * attrSize;
    }

    /** 按属性名查找，优先 android 命名空间，其次任意命名空间。返回属性序号或 -1。 */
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
            if (fallback < 0) fallback = i;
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
            // 校验 element chunk 基本结构
            for (Chunk c : doc.chunks) {
                if (c.type == CHUNK_START_ELEMENT) {
                    if (c.bytes.length < 36) throw new IllegalArgumentException("start element chunk too short");
                    int attrStart = u16(c.bytes, 24);
                    int attrSize = u16(c.bytes, 26);
                    int attrCount = u16(c.bytes, 28);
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
                // 无命名空间属性（如 package）：优先 ns=-1
                int count = u16(c.bytes, 28);
                int fallback = -1;
                for (int i = 0; i < count; i++) {
                    int off = attrOff(c, i);
                    String n = poolStr((int) u32(c.bytes, off + 4));
                    if (!attrName.equals(n)) continue;
                    if ((int) u32(c.bytes, off) == NO_INDEX) return i;
                    if (fallback < 0) fallback = i;
                }
                return fallback;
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
            String raw = poolStr((int) u32(c.bytes, off + 8));
            if (raw != null) return raw;
            int dt = c.bytes[off + 15] & 0xff;
            int dv = (int) u32(c.bytes, off + 16);
            if (dt == TYPE_STRING) return poolStr(dv);
            if (dt == TYPE_REFERENCE) return "@" + hex8(dv);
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
            String s = attrStringValue(c, ai);
            if (s != null) {
                try {
                    return Integer.valueOf(s.trim());
                } catch (NumberFormatException e) {
                    return null;
                }
            }
            return null;
        }

        Boolean attrBool(Chunk c, String attrName) {
            int ai = findAttr(c, attrName, true);
            if (ai < 0) return null;
            int dt = attrDataType(c, ai);
            if (dt == TYPE_INT_BOOLEAN || dt == TYPE_INT_DEC || dt == TYPE_INT_HEX) {
                return attrData(c, ai) != 0;
            }
            String s = attrStringValue(c, ai);
            if ("true".equals(s)) return Boolean.TRUE;
            if ("false".equals(s)) return Boolean.FALSE;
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
            byte[][] encoded = new byte[count][];
            int[] offsets = new int[count];
            int pos = 0;
            for (int i = 0; i < count; i++) {
                encoded[i] = encode(newStrings.get(i), utf8);
                offsets[i] = pos;
                pos += encoded[i].length;
            }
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
            if (utf8) newFlags |= 0x100; else newFlags &= ~0x100;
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
                int len = u16(b, pos);
                pos += 2;
                if ((len & 0x8000) != 0) {
                    if (pos + 2 > b.length) throw new IllegalArgumentException("utf16 string out of bounds");
                    len = ((len & 0x7fff) << 16) | u16(b, pos);
                    pos += 2;
                }
                if (len < 0 || pos + len * 2 + 2 > b.length) {
                    throw new IllegalArgumentException("utf16 string out of bounds len=" + len);
                }
                StringBuilder sb = new StringBuilder(len);
                for (int i = 0; i < len; i++) sb.append((char) u16(b, pos + i * 2));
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
                byte[] bytes = encodeUtf8(s);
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
