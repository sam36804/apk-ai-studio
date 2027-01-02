# TEST_REPORT 9.1.9/code185（第五阶段）

环境：桌面 Linux，JDK17，android-34，node；无真机。
基线：Sam v9.1.8（13 站无 Eva 定版补修条目，见交付文档）。

- 新增 JS v919_test 12/12：Skill 存储满假成功、资源采样节流/环形/
  趋势/增长疑似、无 heap UNVERIFIED、清理计划引用保护、快照 keep、
  故障分类 12 类、生产接线、最终门禁回归、Skill 全链探针（对话+
  Agent 请求体标记、停用不注入、覆盖新内容）、文件选择器接线探针、
  导入 Skill 入下拉可选/选中启用注入一次/停用删除同步。
- 新增 Java V919IntegrationTest 9 PASS：引用最旧快照清理不删、
  字节超限不删引用、损坏快照不删计数、版本/接线断言。
- run_all root：PASS 行 2814，FAIL 仅 V770 沙箱网络 9 项+汇总
  （已知环境，基线同项）。
- run_all nobody（uid=65534）：PASS 行 2812，FAIL V770 9 + v560/v570 暂存缺 build/dex 两项（root 同项过）。不报双身份全绿。
- 真编译 BUILD_OK/VERIFY_OK 9.1.9/code185，本地新钥匙
  cert a790916d…c439383，不能覆盖正式版，须 Eva 正式重签+盲注入。
- bridge 清单 releases/9.1.9：139 签名/138 唯一名/stray 0。

NOT_TESTED：真机全流程、4 小时持续运行、连续任务、兼容矩阵真机、
故障注入真机、文件选择器真机点选、Skill 真机导入→下拉→注入、
Magpie LIVE。正式签名覆盖 BLOCKED 等 Eva。不标 PASS。
