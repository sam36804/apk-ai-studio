# TEST_REPORT v9.1.0（版本八：全系统集成与发布门禁）

- 基线 v9.0.18/code175（parent 1f8d03d4，Eva 验收定版），本版 9.1.0/code176/cap-48。
- Eva 三处补修带入（JS+Java 同口径）：cwd `..` 穿越归一化拒绝、
  flavor release bundle 人工门、多 flavor 括号配对解析。
- UNIT：v910_test.js 7/7（补修三处、跨模块一致性、A-G 场景、压力有界、
  发布门禁）；V910IntegrationTest Java 15 PASS；v9018 回归 JS 8/8、Java 21 PASS。
- 回归：run_all 1552 PASS 行（^PASS 计数，基线 1531），FAIL 仅 V770 沙箱
  网络环境 9 项 + 套件汇总行（历版同口径）；V533 版本断言漏同步一处
  （:-175）已修并单跑 PASS=18/FAIL=0，未全量重跑，明示。
- 构建：CI 临时签名真编译 BUILD_OK/VERIFY_OK code176，
  package com.lvmancang.apkaistudio；不能覆盖正式版，待 Eva 正式重签+盲注入。
- 集成判定：模块接口审计全在；跨模块一致性/场景/压力为桌面逻辑验证，
  不冒充真机端到端。
- DEVICE/LIVE：真机验收、真实 Magpie、端到端 A-G 真机场景、多小时任务、
  设备重启恢复均 NOT_TESTED；nobody 未跑。
- 发布门禁：因真机/LIVE/E2E 未跑，v910ReleaseGate 如实 BLOCKED；
  本版交人工验收，不得宣称正式发布完成。
