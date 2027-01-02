# TEST_REPORT 10.0.0/code186（最终阶段）

环境：桌面 Linux，JDK17，android-34，node；无真机。
基线：Sam v9.1.9（13 站无 Eva 定版条目，见交付文档）。

- 新增 JS v1000_test 4/4：硬门禁 BLOCKED/PASS、六大类证据、
  评分钳制不越门禁、Skill 下拉选中即用单选探针（只注入选中、
  选内置不注入、启用自动选中、停用清选中、请求体一份）、接线。
- 新增 Java V1000FinalReleaseTest：硬门禁/评分/版本/接线。
- run_all root：PASS 行 2828，FAIL 仅 V770 沙箱网络 9 项+汇总
  （已知环境，基线同项）。
- run_all nobody（uid=65534 实证）：PASS 行 2825，FAIL V770 9
  + v560/v570 暂存缺 build/dex 两项（root 同项过）+ step2
  时序 1 项。不报双身份全绿。
- 真编译 BUILD_OK/VERIFY_OK 10.0.0/code186，CI 临时签名
  cert 851238c6…c438，APK 5,790,957 字节 sha256
  5be13651245044dfc4d70c7d6486bfe4b555d9d1ae4692cc56535be2aafc7b65，
  不能覆盖正式版，须 Eva 正式重签+盲注入。
- release_audit OK（5 WARN 个人版项）；bridge 清单
  releases/10.0.0：139 签名/138 唯一名/stray 0。

NOT_TESTED/BLOCKED：真机全流程、正式签名覆盖升级、旧版升级
与数据迁移真机、Magpie/Tunnel LIVE、4 小时长任务、Skill
真机导入→下拉→注入。硬门禁 BLOCKED，不标正式发布。
