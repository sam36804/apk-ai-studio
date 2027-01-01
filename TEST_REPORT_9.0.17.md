# TEST_REPORT 9.0.17（版本六：长任务断点恢复与幂等）

- 版本 9.0.17 / code174 / cap-48，parent v9.0.16 定版 02bacc84（含 Eva 熔断补修带入）
- 专项 UNIT：v9017_test.js 7/7（分类/operationId 确定性/台账判定/
  检查点 schema v2 与迁移/恢复计划/熔断 half-open 探针失败重开/审计）；
  V9017LedgerTest Java 源码断言 11 PASS（TaskStore 依赖 Android，
  桌面源码口径，真机 NOT_TESTED）；v9016_test.js 回归 12/12。
- run_all 全量 1500 PASS 行；FAIL：V770HttpEngineTest 9 项沙箱网络
  环境失败（基线同口径）+ step2 压力时序超时 1 项（基线 v9.0.16
  同机同失败，已对照复跑，非本版回归）+ V533 版本断言漏同步
  （:-173）已修，未全量重跑（报告明示）。
- 真编译 BUILD_OK/VERIFY_OK code174，CI 临时签名不能覆盖正式版，
  须 Eva 正式重签+盲注入。
- NOT_TESTED：真机进程被杀恢复、设备重启、真实安装/提交中断、
  Magpie LIVE、nobody 身份。
