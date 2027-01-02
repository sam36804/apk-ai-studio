# TEST_REPORT 9.1.2（阶段0 基线 + 阶段1 桥兼容 + 阶段2 竞态 + 阶段3 数据分析）

- 基线 v9.1.1/code177（v911 副本，400 文件 SHA 清单 releases/9.1.2/baseline_files.sha256）→ 候选 9.1.2/code178/cap-48。
- 阶段0 PASS：基线构建 BUILD_OK/VERIFY_OK code177 正式证书；run_all root/nobody 均 1605 PASS 行，FAIL 仅 V770 沙箱网络环境 9 项。详见 releases/9.1.2/baseline_report.md。
- 阶段1 本地 PASS / 真 WebView BLOCKED：桥清单 bridge_api_manifest.json（139 签名/138 唯一名，139 vs 142 差异已解释），反射测试 V912BridgeCompatTest 868 断言与清单零差异，JS 专项 v912_test.js 20 项。详见 releases/9.1.2/bridge_compatibility_report.md。
- 修复：dispatch KNOWN 漏登记 backup* 七法、错位 @JavascriptInterface、v903 deleteFile 假回滚；17 个 Bridge 中间类改 public 消除 synthetic 转发（139→0）。
- run_all root/nobody 均 2495 PASS 行（含新增逐方法断言），FAIL 仅 V770 环境 9 项，退出码 1。
- 真编译 BUILD_OK/VERIFY_OK code178，正式证书 b8967ac6…c9aa，APK output/APK_AI工坊_v9.1.2.apk sha256 992d760fe8af73b4aeebbac224a4065b3b9856d8ee3ccc6679fe88ce8c73ccb9。个人版盲注入未做。
- 阶段2 本地 PASS / 真机 BLOCKED：chat.js 状态机 CREATED→RUNNING→终态唯一+统一幂等清理，修 7 处竞态（迟到回调复活闸门、grace 定时器泄漏、cancelCall 抛错挂死、同步抛错不清理、owner 索引残留、callId 碰撞、无页面销毁清理）；JS 压力 1205 调用+50 停止/重启、Java CallGate 600 调用竞态，残留归零。详见 releases/9.1.2/long_task_race_test_report.md。
- 阶段3 本地 PASS / 真机 BLOCKED：分析调用链核对+3 真实样本（签到演示/电信助手/工坊，哈希见报告）全模式端到端+合成多 dex 重复定义+损坏输入明确错误；未改分析实现。真实多 dex/混淆样本本地无，BLOCKED。详见 releases/9.1.2/data_analysis_regression_report.md。
- 阶段2/3 后重构建 BUILD_OK/VERIFY_OK code178 正式证书，APK sha256 d0624ddc3c23a52978887ecf2d0756ad7da47a8f41fc8786cd950cbe57487308（取代上方阶段1 哈希）；run_all root/nobody 均 2542 PASS 行，FAIL 仅 V770 环境 9 项。
- NOT_TESTED/BLOCKED：真 WebView Instrumentation、真机全流程、真实 Magpie LIVE；阶段4-7 未做。
- 阶段4 本地 PASS / 真实 Magpie BLOCKED：mock 故障注入 v912_magpie_test.js 10/10（流式/非流式各10、401/403/404/429/5xx/超时/DNS分类/格式异常、Retry-After退避与超限有限终止、熔断开/半开/探针失败重开/关、流式已输出不切模型、密钥不进日志）；未改 Magpie 实现。详见 releases/9.1.2/magpie_e2e_report.md。
- MCP 适配13站（用户追加）本地+公网 PASS / 真机 NOT_TESTED：双协议自动识别（13站分块+旧hub，信封v2不变），V912Mcp13Test 3/3、v912_mcp_client_test.py 6/6；13站公网往返 req=evab5b3df5613759774 请求条目 itm_myd8a54p6c466cb5b95e0140 响应条目 itm_myd8a9h3815e2833222fc63e，19.3s HMAC/哈希核对一致。详见 releases/9.1.2/mcp_13_relay_report.md。
- 阶段4后重构建 BUILD_OK/VERIFY_OK code178 正式证书，APK sha256 09dde19487c4273ac991f96779265bfc806e4929a7b12252bb14b197f8173c33（取代上方哈希）；run_all root 2561 PASS 行（2542+新增19），FAIL 仅 V770 环境 9 项；nobody 2560 PASS 行，FAIL 为 V770 9 项+step2压力50次超时1项（nobody 单跑 run_tests.js 该项 PASS，负载抖动）。日志 releases/9.1.2/logs/stage4_run_all_{root,nobody}.log。
- 阶段5 本地 PASS / 真机 BLOCKED：新增 V912RecoveryTest 34 项（磁盘满真 ENOSPC /dev/full、权限拒绝、写入中断/部分提交 recover、journal 截断 NEEDS_RECOVERY 隔离、提交中外部修改、备份捕获/恢复磁盘满、断点恢复判定矩阵、javac 自主构建闭环失败→诊断→有限修复→再构建→产物校验）；修复 FileTransaction journal 损坏拖垮整批恢复、FileBackupStore 恢复临时文件残留。详见 releases/9.1.2/workspace_build_recovery_report.md。
- 阶段6 PASS（梳理）：docs/architecture/bridge-module-boundaries-v912.md 冻结 Bridge 各层职责/依赖方向/迁移规则，不大重写、未改 JS Bridge 行为。
- 阶段7 本地 PASS / 真机 BLOCKED：干净构建公开版 BUILD_OK/VERIFY_OK code178 正式证书 b8967ac6…c9aa，sha256 98f466f1e88f943a8db157adc86744eb98adad6a35563f09b0a1de90fe601fdf；个人版盲注入 14250B 哈希一致（内容未查看，只进个人版，公开版无 personal_prompt 资产），sha256 9fc6f47795963a01eac53a8a83660b6a9d1b6a42c3132b6159d0ecdcdf8704f2；MCP 占位地址改通用示例去具体域名后重构建。
- run_all root/nobody 均 2595 PASS 行（2561+新增34），FAIL 仅 V770 沙箱网络环境 9 项 + step2 压力50次超时抖动 1 项（单跑 run_tests.js 复跑 3/3 全过 133/133，logs/stage7_step2_rerun.log）；退出码 1。日志 releases/9.1.2/logs/stage7_run_all_{root,nobody}.log。注：首轮 root 全量曾因 /tmp tmpfs 被历次测试残留填满出现大面积 ENOSPC 假失败，清残留后重跑得上述结果；V912RecoveryTest 已加自清理。
- 10 份交付报告齐全放 releases/9.1.2/（baseline/bridge清单json/bridge兼容/竞态/分析/magpie/workspace构建/device_test/release_manifest/CHANGELOG_9.1.2，外加 mcp_13_relay_report 单列）；device_test_report 真机项全 BLOCKED，不标记发布候选。源码 zip 放 releases/9.1.2/，扫描无 keystore/personal_prompt.txt 文件/私人域名/邮箱/Key。未上传 GitHub。
