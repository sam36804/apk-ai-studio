# TEST_REPORT 9.0.15（Java 文件级备份与恢复，任务书版本四）

- 专项 UNIT：V9015BackupTest（Java 桌面：小/中/大 8MB/多文件/目录/
  链接/冲突/损坏/穿越/容量/清理/重启恢复）+ v9015_test.js
  （索引无正文、fail-closed、重启查询、legacy 明示）。
- 回归：run_all 全量（结果见交付报告）。
- 构建：CI 临时签名真编译 VERIFY_OK code172/9.0.15，
  不能覆盖正式版，待 Eva 正式重签+盲注入。
- DEVICE/LIVE：真机、Magpie NOT_TESTED。nobody 身份未跑。
