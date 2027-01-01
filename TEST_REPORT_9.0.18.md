# TEST_REPORT 9.0.18（任务书版本七：自主编译闭环）

- 基线 v9.0.17/code174（parent 447853a8），本版 9.0.18/code175/cap-48。
- UNIT：v9018_test.js 8/8（画像/白名单命令/命令规格/日志诊断/修复判定/分层产物设备/构建报告/闭环接线）；V9018BuildLoopTest Java 21 PASS（真跑 BuildLoop 纯逻辑）。
- 回归：run_all 1531 PASS 行（^PASS 计数，基线约 1502 + 新增 29），FAIL 仅 V770 沙箱网络环境 9 项 + 套件汇总行（历版同口径，非本版回归）。
- 构建：CI 临时签名真编译 BUILD_OK/VERIFY_OK code175，package com.lvmancang.apkaistudio；不能覆盖正式版，待 Eva 正式重签+盲注入。
- DEVICE/LIVE：真机安装启动、真实 Gradle 工程、Magpie 均 NOT_TESTED；nobody 未跑。
- 安全：包内无 release.keystore/personal_prompt/真实凭据（debug.p12 为基线既有件）。
