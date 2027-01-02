# TEST_REPORT 9.1.8/code184（Sam，2027-01-02）

基线：Sam v9.1.7 源码 sha256 1612be4d5360f4907a3d8c8065659bee5b59105d4d957026ce8c419ddd2443db（Eva 已验收定版）。
任务书：13 站 itm_mydsmzgs438b38fe3defc493，sha256 ad4f41860ae4add3dd01b00707b5c60fd6ce10455337fbd28ff60a4a5840feca（下载核哈希一致）。
本版只做 9.1.8 阶段（APK 修改/构建/签名/安装/运行闭环）+ Skill 安装新增项，停下等 Eva 验收，未进 9.1.9。

## 审计
已有：修改事务/快照、Packer 预检/签名校验/对齐、系统解析比对、
install-multiple/Session、S5 分层、崩溃归档/连败停/回滚、最终验收门禁。
缺口：无结构化画像；产物验证未查 DEX 头/新鲜度；安装前无签名/minSdk/
ABI/降级预检；冒烟无计划校验；无用户 Skill 安装。

## 本版改了什么（接生产链）
- ApkChain 画像：SHA-256/包名/版本/minSdk/targetSdk/DEX 数与头校验/
  Native ABI/组件权限计数/入口/split/资源摘要，未知明示。
- BridgePack 产物验证：ZIP/Manifest/DEX/预期包名版本/新鲜度，
  旧产物冒充拒绝，问题降 failed。
- BridgeInstall 安装前预检：签名兼容（不一致未授权卸载 block）、
  minSdk、ABI、降级明示；block 未卸载未安装。
- 冒烟计划校验 Java/JS 同口径：预期+超时必填，未授权操作拒绝。

## 新增项：Skill 安装（单独标明）
设置页文件选择器导入 .md，用户自选；单文件上限 256KB、最多 50 个；
列表查看/启用/停用/删除；同名覆盖先确认（保留启用状态）；
启用后注入 Agent 与对话 system 上下文，总上限 65536 字超限明示截断；
只存本机 localStorage，不上传。

## 测试样本对照（任务书十一）
简单/多 DEX/Native ABI：桌面合成样本 PASS（V918ApkChainTest）。
Split/覆盖/签名不一致/Manifest 异常：预检与既有 install-multiple
逻辑桌面 PASS，真实安装 NOT_TESTED。正常启动/立即崩溃/延迟崩溃/
关键功能：既有 S5/崩溃套件覆盖逻辑，真机 NOT_TESTED。

## 测试与构建（实测）
- 新增 JS v918_test 6/6；Java V918ApkChainTest V918_PASS 17。已接 run_all。
- run_all root：PASS 行 2792，FAIL 仅 V770 沙箱网络 9 项+汇总（已知环境）。
- run_all nobody（uid=65534 实证）：PASS 行 2790，FAIL 为 V770 9 项 + v560/v570 暂存删 build/dex 两项（root 同项过）+汇总。不报双身份全绿。
- 真编译 BUILD_OK/VERIFY_OK 9.1.8/code184，本地新钥匙 cert
  76230434…ce75，不能覆盖正式版，Eva 正式重签+盲注入；钥匙已删不进包。
- bridge 清单 releases/9.1.8：139 签名/138 唯一名/stray 0。

## 未验（NOT_TESTED/BLOCKED）
真机覆盖/全新/降级安装、Split 真装、启动 A-E 分层、冒烟真执行、
Skill 文件选择器真机导入、正式签名覆盖：NOT_TESTED/BLOCKED，不标 PASS。
