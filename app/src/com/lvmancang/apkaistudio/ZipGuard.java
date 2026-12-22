package com.lvmancang.apkaistudio;

import java.io.File;
import java.io.IOException;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** 解包/索引闸门纯逻辑（桌面可测）：条目数、解压总量、单条目、
 *  压缩比、磁盘余量。阈值按正常大包留足余量（53MB 多 dex、
 *  几千文件远在限内），只拦异常膨胀/损坏 zip 占满磁盘或
 *  无限枚举；超限抛 IOException 明示数字，调用方中断并删临时。 */
public final class ZipGuard {
    private ZipGuard() {}

    /** 最大条目数：正常 APK 几千条，大型包数万条，10 万封顶。 */
    public static final int MAX_ZIP_ENTRIES = 100000;
    /** 解压总量上限 4GiB（53MB 大包解压后通常 <500MB）。 */
    public static final long MAX_EXTRACT_BYTES = 4L * 1024 * 1024 * 1024;
    /** 单条目解压上限 2GiB（大 .so/dex 远小于此）。 */
    public static final long MAX_ENTRY_BYTES = 2L * 1024 * 1024 * 1024;
    /** 压缩比上限：仅对解压后 >=16MiB 的条目判定，
     *  正常文本/dex 压缩比约 <20，200 已是异常膨胀。 */
    public static final long MAX_COMPRESSION_RATIO = 200;
    public static final long RATIO_MIN_BYTES = 16L * 1024 * 1024;
    /** 解包后至少保留的磁盘余量。 */
    public static final long DISK_MARGIN_BYTES = 64L * 1024 * 1024;

    /** 重复条目统一口径（v4.4.23 P2-3）：索引/解包/校验一律明确
     *  拒绝，不保留首条也不覆盖末条。Android 各解析路径对同名条目
     *  取首/取末并不一致（ZipFile.getEntry、PackageManager、apksig
     *  中央目录扫描口径不同），含重复条目的包在分析与安装时可能
     *  看到不同内容（经典条目歧义），拒绝是最安全一致的口径。
     *  目录条目同名同样拒绝，正常 APK 不会出现。 */
    public static String duplicateError(String name) {
        return "APK 含重复条目，已拒绝（索引/解包/校验口径一致，"
                + "不保留首条也不覆盖末条）: " + name;
    }

    /** seen 集合登记一个条目名，重复抛统一文案 IOException。 */
    public static void checkNoDuplicate(Set<String> seen, String name)
            throws IOException {
        if (!seen.add(name)) throw new IOException(duplicateError(name));
    }

    /** 扫描中央目录找第一个重复条目名，无重复返回 null。
     *  只读中央目录不解压内容；文件不可读抛 IOException。 */
    public static String findDuplicate(File zipFile) throws IOException {
        ZipFile zip = new ZipFile(zipFile);
        try {
            Set<String> seen = new HashSet<String>();
            Enumeration<? extends ZipEntry> en = zip.entries();
            while (en.hasMoreElements()) {
                String name = en.nextElement().getName();
                if (!seen.add(name)) return name;
            }
            return null;
        } finally { zip.close(); }
    }

    public static boolean ratioExceeded(long size, long compressedSize) {
        if (size < RATIO_MIN_BYTES || compressedSize <= 0) return false;
        return size > compressedSize * MAX_COMPRESSION_RATIO;
    }

    /** 磁盘余量检查：needed 为预估解压总量。usableSpace 返回 0
     *  视为未知（部分文件系统），不误拦；能测到则必须够
     *  needed + 余量，否则明示拒绝、不开始解包。 */
    public static void checkDisk(File dir, long neededBytes)
            throws IOException {
        if (dir == null || neededBytes <= 0) return;
        long usable = dir.getUsableSpace();
        if (usable <= 0) return;
        if (usable < neededBytes + DISK_MARGIN_BYTES)
            throw new IOException("解包闸门拒绝：磁盘余量不足"
                    + "（可用 " + usable + " 字节，预估解压 "
                    + neededBytes + " 字节，需再留余量 "
                    + DISK_MARGIN_BYTES + " 字节），未开始解包，"
                    + "请清理空间后重试");
    }

    /** 一次解包/索引的累计预算：先 checkDeclared（中央目录声明值，
     *  解包前预检），流式写入/哈希时 beginActual + addBytes
     *  按实际字节复核（声明值说谎也拦得住）。 */
    public static final class Budget {
        private final int maxEntries;
        private final long maxTotalBytes;
        private final long maxEntryBytes;
        private int entries;
        private long declaredTotal;
        private long actualTotal;
        private long entryActual;
        private long entryCompressed = -1;

        public Budget() {
            this(MAX_ZIP_ENTRIES, MAX_EXTRACT_BYTES, MAX_ENTRY_BYTES);
        }
        public Budget(int maxEntries, long maxTotalBytes,
                      long maxEntryBytes) {
            this.maxEntries = maxEntries;
            this.maxTotalBytes = maxTotalBytes;
            this.maxEntryBytes = maxEntryBytes;
        }
        public int entries() { return entries; }
        public long declaredTotal() { return declaredTotal; }
        public long actualTotal() { return actualTotal; }

        /** 声明值预检：条目计数、单条目、总量、压缩比。
         *  size/compressedSize 为 -1（未知）时跳过对应项，
         *  实际字节由 addBytes 兜底。 */
        public void checkDeclared(String name, long size,
                                  long compressedSize) throws IOException {
            entries++;
            if (entries > maxEntries)
                throw new IOException("解包闸门拒绝：条目数超过上限 "
                        + maxEntries + "（已扫描 " + entries
                        + " 条，当前条目 " + name + "），已中断，"
                        + "临时文件已清理");
            if (size > maxEntryBytes)
                throw new IOException("解包闸门拒绝：单条目解压大小超过上限 "
                        + maxEntryBytes + " 字节（条目 " + name
                        + " 声明 " + size + " 字节，已扫描 " + entries
                        + " 条），已中断，临时文件已清理");
            if (size > 0) {
                declaredTotal += size;
                if (declaredTotal > maxTotalBytes)
                    throw new IOException("解包闸门拒绝：解压总量超过上限 "
                            + maxTotalBytes + " 字节（累计声明 "
                            + declaredTotal + " 字节，已扫描 " + entries
                            + " 条，当前条目 " + name + "），已中断，"
                            + "临时文件已清理");
            }
            if (ratioExceeded(size, compressedSize))
                throw new IOException("解包闸门拒绝：条目压缩比异常"
                        + "（条目 " + name + " 解压 " + size
                        + " 字节 / 压缩 " + compressedSize + " 字节，"
                        + "超过上限 " + MAX_COMPRESSION_RATIO
                        + " 倍，已扫描 " + entries + " 条），已中断，"
                        + "临时文件已清理");
        }

        /** 开始流式处理一个条目，重置本条目实际计数。 */
        public void beginActual(long compressedSize) {
            entryActual = 0;
            entryCompressed = compressedSize;
        }

        /** 实际字节累计复核（写入/哈希每块调用）。 */
        public void addBytes(String name, long n) throws IOException {
            entryActual += n;
            actualTotal += n;
            if (entryActual > maxEntryBytes)
                throw new IOException("解包闸门拒绝：单条目实际解压超过上限 "
                        + maxEntryBytes + " 字节（条目 " + name
                        + " 已写 " + entryActual + " 字节），已中断，"
                        + "临时文件已清理");
            if (actualTotal > maxTotalBytes)
                throw new IOException("解包闸门拒绝：实际解压总量超过上限 "
                        + maxTotalBytes + " 字节（已累计 " + actualTotal
                        + " 字节，已扫描 " + entries + " 条），已中断，"
                        + "临时文件已清理");
            if (ratioExceeded(entryActual, entryCompressed))
                throw new IOException("解包闸门拒绝：条目实际压缩比异常"
                        + "（条目 " + name + " 已解压 " + entryActual
                        + " 字节 / 压缩 " + entryCompressed + " 字节，"
                        + "超过上限 " + MAX_COMPRESSION_RATIO
                        + " 倍），已中断，临时文件已清理");
        }
    }
}
