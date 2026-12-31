# 已知风险（v5.4.0）

## 高
1. MainActivity 约 683KB/12529 行、117 个桥方法：改动回归面大。
   v5.4.0 只迁 PermissionCoordinator；后续每版迁一个职责（见交付报告建议）。
2. 重型组件同进程：jadx/DexKit(native)/大 DEX 索引 OOM 或 native 崩溃
   可拖垮主进程。已有串行锁+内存守卫+封顶，未做独立进程隔离。
3. 真机证据不足：桌面探针全过不等于安卓 17 真机可用（DexKit native、
   LSPosed 注入、覆盖升级、保活、抓包通道均需真机回传）。

## 中
4. 权限面宽：MANAGE_EXTERNAL_STORAGE/QUERY_ALL_PACKAGES/
   REQUEST_INSTALL_PACKAGES 为工坊功能必需（见 permission-audit.md），
   应用商店审核与用户信任成本高；个人自用口径保留。
5. usesCleartextTraffic=true：用户自配 AI/抓包服务器可能是局域网 http，
   明文点已清单化（permission-audit.md），生产通信优先 https 靠配置。
6. debug.p12 随包分发（Packer 重打包测试签名用，公开测试钥匙）：
   任何人可提取，不能当正式钥匙；v5.4.0 构建闸门防其参与工坊正式签名。
7. PluginConfigProvider exported 只读导出插件配置（不含密钥）：
   同设备其它应用可读插件清单，个人自用可接受，公开分发需再评估。
8. dexlib2 不支持 dex 040+/invoke-custom/注解；jadx 方法级仍整类反编译，
   大类堆峰值高（桌面实测 MainActivity 整类约 236MB）。

## 低/已治理
9. README 顶部版本曾停 v5.2.0 与实际不一致，v5.4.0 已修正并加探针断言。
10. 日志脱敏曾漏 JSON 引号键/Cookie 整值/部分 URL 参数，v5.4.0 已扩围+单测。
11. 单 dex 方法数接近上限：build.sh 多 dex 打包备用，新增依赖须测方法数。
