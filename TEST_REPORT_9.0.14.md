# TEST_REPORT v9.0.14（versionCode 171，状态机与事务语义统一）

- 基线：v9.0.13 补齐版 parent sha256 47e94e3b…0650（Eva 已验收通过）。
- UNIT：tests_v272/v9014_test.js V9014_PASS 65 + V9014StateTest
  V9014_JAVA_PASS 47。覆盖：四层状态转换全表/非法迁移审计/终态不可逆、
  partial/unverified 不完成、工具成功但证据 UNKNOWN 不 VERIFIED、
  证据 FAIL、必需节点未完成 PARTIAL、旧 SUCCEEDED/done 迁移
  UNVERIFIED、未知状态 NEEDS_RECOVERY、重启中间态 PAUSED、损坏存储
  隔离、宽松判断静态扫描（chat 仅 UI 刷新白名单）、事务孤儿
  PREPARED 对账+截断容忍、工具档位恢复判定不 REUSE。
- 回归：run_all 1449 PASS 行，FAIL 仅 V770 环境 9 项已知
  （沙箱网络）+ 其套件汇总行，与基线 1446 同口径（+3 PASS 行：
  v9014 JS 1 行 + Java 47 行 - 旧断言口径变化）。
- 构建：本地新钥匙真编译 BUILD_OK / VERIFY_OK code171/9.0.14，
  不能覆盖正式版，待 Eva 正式重签+盲注入；钥匙未入源码包。
- DEVICE/LIVE：真机杀进程恢复、正式签名覆盖、真实 Magpie
  NOT_TESTED / UNVERIFIED。
- 已知问题：MCP partial 外部 isError 接口保持不变（内部状态不按
  成功计）；TaskStateMachine.java 退役保留历史测试，生产无调用方；
  旧 SUCCEEDED 任务显示为 UNVERIFIED（预期口径）；纯写文件任务
  write_file 平文 OK 为 unverified 档，终态多为 UNVERIFIED（诚实口径，
  非回归）。
