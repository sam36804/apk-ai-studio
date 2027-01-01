# TEST_REPORT 9.1.1（拆 MainActivity 巨石，纯重构）

- 基线 v9.1.0/code176（sha 2c2e9640…ac1ca）→ 候选 9.1.1/code177/cap-48。
- MainActivity 13106 行/723739 字节 → 875 行/40493 字节（<2000 行目标）。
- 桥 @JavascriptInterface 方法清单拆分前后 diff 为空（139 条目含重载）。
- 专项 v911_test.js：V911_PASS 6。
- run_all root：1553 PASS 行，FAIL 仅 V770 沙箱网络环境 9 项 + 套件汇总（历版同口径）。
- run_all nobody：见交付报告（双身份）。
- 真编译 BUILD_OK/VERIFY_OK code177，CI 临时签名不能覆盖正式版，须 Eva 正式重签+盲注入。
- NOT_TESTED：真机全流程（桥反射、覆盖升级、杀进程恢复、MCP/抓包/安装）、真实 Magpie LIVE。
