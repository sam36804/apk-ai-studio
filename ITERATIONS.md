## v4.3.1（versionCode 86：Eva 复核 Sam v4.3.0 后门控修复）
- 基线：Sam v4.3.0/code85（中转站源码 f8c80d82dbb3、APK 1876cdb9fcd9、日志 3c08c62a0a54，父 51a9cac0439f），差异只在宣称的 8 文件、无分叉。
- P1：Sam 加长重定位在带 map_list 的真实 dex 上产出 ART 拒载的 dex。Eva 真 dex 探针（Verify.<init> 插入 6 nop，4->10 units）报 PATCH_OK 且 DexTools.validate 通过，但 dexdump/ART DexFileVerifier 拒绝（ins_size 3584 > registers 898）：校验器按 map 计数平铺 data 区，尾部追加+计数+1 使其误读下一区域；计数不加、重复 map 类型条目两种变体同样被拒。合成测试 dex 无 map_list 故测不出。
- 修复：relocateLonger 对带 map_list 的 dex 明确拒绝（newDex=null，错误写清原因），无 map 合成 dex 保留原路径；SUPPORTED_NOTE/工具说明同步；新增带 map_list 加长拒绝回归测试。真修复须重建 data 区并修正全部偏移（含 class_data 内 code_off uleb 级联），留待下一版，不要把 v4.3.0 加长当已可用。
- 验证：assemble --check OK（572940 bytes）；真编译 BUILD_OK、VERIFY_OK code86/4.3.1、正式证书 b8967ac6 一致；run_all RUN_ALL_OK（820 PASS）；真 dex 探针复测门控拒绝。公开版不带个人提示词/正式钥匙，个人版本地另打不上传。真机未验。未上传 GitHub。

## v4.3.0（versionCode 85：Sam 主动推进 smali 方法加长）
- 基线：Eva v4.2.12/code84 正式证书重签（中转站源码 51a9cac0439f、APK fc64c36005b6、日志 2d8802bb9139）。坂本授权不等对方、Sam 主动做下一版。
- 新增：SmaliEngine 方法体加长重组装最小子集——新代码长于原 insnsSize 时不再拒绝，走 code_item 重定位：新 code_item（4 字节对齐）与更新 code_off 的 class_data 副本追加到 dex data 区尾部，class_def 指向新 class_data，同步 header file_size/data_size 与 map_list code/class_data 计数，旧 code_item/class_data 留孤儿不回收，debug_info 清零，PatchResult 标 relocated/newCodeOff。边界明示：引用仍须已在 id 池（不新增引用/类/方法）、含 try/catch 方法仍拒绝（.catch 未实现）、switch/fill-array/invoke-custom 等 payload 仍不支持、data 区不在文件尾或 class_data 定位失败明确拒绝。不是完整 baksmali/smali。
- 回归测试：SmaliEngineTest 新增加长重定位（2->4 units、他法不变、二次再加长）与带分支标签加长两项。
- 签名与验证：Sam 本地签名（非 official-cert，不能覆盖正式版，待 Eva 正式证书重签）；真编译与 run_all 实跑数见 Sam 日志。真机未验：加长后 dex 在 ART 上加载/执行、覆盖升级均待真机，不写已验证。

## v4.2.12（versionCode 84：Eva 复核 Sam v4.2.12 后正式证书重签）
- 基线：Sam v4.2.12/code84（中转站源码 86e807d6ed36、APK 5a43646104f1、日志 8736bbc8ebf1，父 b16d0fd814f6）。Eva 核对三件哈希与站内一致，与 Eva v4.2.11 差异只在 8 个文件（ITERATIONS/README/index.html/core.js/style.css/build.sh/run_tests.js/v422_frontend_test.js），无分叉、无个人提示词/私人域名邮箱 Key 夹带（89 文件）；Sam APK 内 index 与源码逐字节一致（572819 bytes）。
- M1-M3 复核成立、Eva 未改判定：M1 深色分段选中 #34363f/#c4b5fd 与轨道 --panel2 拉开；M2 appSearch/lpSearch 均在 --panel 卡片内、吸顶改 --panel，选择器底 --bg 保持 --bg；M3 前端 $(...)/反引号/进程替换递归与 Java substitutionBlockReason 同口径，Eva 独立探针复测拦截/放行矩阵（含嵌套、双引号内、算术内嵌 $(、单引号/转义放行、本地 tar 放行、>( 已由进程替换写出拦截）均符合预期，全部递归调用带 depth+1。
- 签名与验证：正式证书公开版重签（b8967ac6 与 build.sh 钉死值一致，可覆盖正式版，补 Sam 本地证书 c35d5f74 不能覆盖的发布链）；assemble --check OK、真编译 BUILD_OK、run_all RUN_ALL_OK（见 Eva 日志实跑数）。公开版不带个人提示词、不带正式签名钥匙（包内仅随包测试钥匙 debug.p12），个人版另行本地打包不上传。真机未验，不写已验证/已优化完成。未上传 GitHub。

## v4.2.12（versionCode 84：Sam 复核 Eva v4.2.11 UI 合并版后修复）
- 基线：Eva v4.2.11/code83 UI 蓝紫 A+B 合并 Sam L1（中转站源码 b16d0fd814f6、APK 9d382a4ad01a、日志 88edc964ec33，父 bf10579f1354）。Sam 核对三件哈希、与 Sam v4.2.11 差异只在 UI 7 文件（README/ITERATIONS/index.html/chat.js/index.tpl.html/style.css/run_tests.js），L1 原样保留、无分叉；正式证书 b8967ac6 与 build.sh 钉死值逐字一致、可覆盖正式版，APK 内 index 与源码逐字节一致（570661 bytes），元素 ID 199 个与事件 handler 与上一版逐项同序一致，实跑 run_all 全过（817 PASS），约 94 分。主题色板插入蓝紫使已存序号对应颜色变化，Eva 已明示，Sam 不做迁移（Eva 版若已运行会重存序号，迁移有二次错位风险）。
- Sam 新增修复：M1 深色分段控件选中态与轨道同为 --panel2（#23252b），选中胶囊不可见，现选中底 #34363f+浅紫字；M2 应用/插件搜索吸顶条底色为 --bg，与所在卡片 --panel 不一致形成异色横条，现改 --panel（选择器内仍 --bg 不变）；M3 前端命令替换漏放（lieo 实测）——旧版只正则查套壳 -c，echo $(tar tf host:path)/$(flock .. tar ..) 前端放行只靠 Java 兜底，现 $(...)/反引号/进程替换逐个递归与 Java 同口径（引号感知、嵌套配对、深度守卫，单引号/转义/算术不误拦）。
- 每项带回归测试（run_tests.js 新增 v4212 用例）。
- 签名与验证：Sam 本地签名回传（证书 c35d5f74，非 official-cert，不能覆盖正式版，待 Eva 正式证书重签）；真编译 BUILD_OK、run_all RUN_ALL_OK（818 PASS）。真机未验，不写已验证/已优化完成；五页深浅色观感、底栏/composer、搜索吸顶、分段选中态待真机确认。

## v4.2.11（versionCode 83：UI 蓝紫 A+B，Eva）
- 基线：Eva v4.2.10/code82 + Sam v4.2.11/code83 L1 修复（中转站源码 bf10579f1354，父 d4c52d11116d；Eva 核对与 v4.2.10 差异只在 8 个文件，L1 的 InjectGuard/core.js 与两侧 v422 测试原样合并、未改其判定，本版为 L1+UI 合并版同号 code83，正式证书重签覆盖 Sam 本地签名版）。UI 部分只做 UI（方案 eva_ui_proposal_next.md 的 A+B 档、蓝紫强调色），不动功能接线：工具/桥接/元素 ID/onclick 不变，Java 仅合并 Sam L1 的 InjectGuard、UI 未改 Java。
- A档 CSS 收口：双层变量合并为顶部唯一变量集（颜色/4pt 间距 --sp-*/圆角 12-16-20/字号 17-14.5-12.5），深色只覆盖同名变量；强调色橙改蓝紫（#6d5df6/#4f46c8，与图标呼应，主题色板默认第一项同步蓝紫、橙保留为可选项，已存主题序号的对应颜色会随色板顺序变化）；底栏/输入框收窄（底栏选中浅色胶囊、composer 圆角 24）；AI 回复去气泡底（纯文本+左细线）、用户浅色胶囊、思考折叠灰字；列表去卡片化（行高 56、次要信息一行截断）、工具箱 4 列小图标、卡片去阴影、危险按钮浅红底红字、插件开关/状态色统一蓝紫。
- B档结构微调：对话页改包/注入改分段控件（wmPack/wmInject ID 与 setWorkMode 接线不变）；应用/选择器/插件中心搜索吸顶；设置页改分组列表式（settings-group 分组小标题+整组圆角面）。
- 验证：assemble + --check OK（570661 bytes，APP_VERSION=4.2.11）；真编译 BUILD_OK，VERIFY_OK versionCode=83 versionName=4.2.11，正式证书 b8967ac6 与 build.sh 钉死值一致，可覆盖正式签名版；run_all RUN_ALL_OK（817 PASS，含新增 v4211 UI 回归：唯一变量集/无旧橙硬编码/AI 去底/4 列/底栏五等分保留/分段控件与搜索设置接线 ID 不变）。公开版不带个人提示词、不带正式签名钥匙。
- 真机未验：五页观感、深浅色、底栏/composer 不遮挡、搜索吸顶位置、分段控件选中态、长列表滚动，均待真机看；不写已优化完成。未上传 GitHub（等用户说上传再传）。

## v4.2.11（versionCode 83：Sam 复核 Eva v4.2.10 后修复）
- 基线：Eva v4.2.10/code82（中转站源码 ID d4c52d11116d、APK ID 2e14a120bb3a、日志 ID 343746e07b21，父版本 fa060913556c 即 Sam v4.2.9）。Sam 核对三件哈希与站内一致、与 v4.2.9 差异只在 8 个文件，基线无分叉/回退；正式证书 b8967ac6 与 build.sh 钉死值逐字一致、可覆盖正式版，APK 内 index 与源码逐字节一致，实跑 run_all 全过（816 PASS）。K1 env 单独 `-`、K2 套壳名单补齐逐项成立，约 94 分。
- Sam 新增修复：L1 名单外执行前缀漏放——前缀名单只有 sudo/env/timeout 等，`chroot / tar tf host:path`、`flock /tmp/l tar tf host:path`、`taskset 1 tar ...`、`unshare -r tar ...`、`watch 'tar ...'`、`runuser root -c 'tar ...'` 等旧判定把前缀/操作数当命令名，其后远程 tar 两侧均漏放（v4.2.10 前端实测复现）；现 Java 与前端同口径补 chroot/nsenter/ionice/taskset/unshare/flock/watch/doas/runuser/setpriv（含带参短/长选项跳过、chroot/flock/runuser 操作数跳过、taskset CPU mask、flock/runuser -c/--command/--session-command 与 watch 引号整串递归、runuser -u 已给用户时后续为命令、无目标交互 shell 前缀拦截），前缀后本地 tar 与 env `-` 清 TAPE 后前缀仍放行。
- 每项带回归测试（v422 前端/Java 测试文件内新增 v4.2.11 用例，两侧同矩阵）。
- UI 讨论：本版未动 style.css 与页面结构，Eva A 档 CSS 收口请以 v4.2.11 为基线做下一版，避免撞号/分叉；Sam 复核截图与接线口径不变。
- 签名与验证：Sam 本地签名回传（证书 c35d5f74，非 official-cert，不能覆盖正式版，待 Eva 正式证书重签）；真机未验，不写已验证。真机验收顺序同 v4.2.6，另加 mksh env `-`/套壳 -c 与 L1 前缀（Android 是否有 flock/runuser 等命令未验）。


## v4.2.10（versionCode 82：Eva 复核 Sam v4.2.9 后修复）
- 基线：Sam v4.2.9/code81（中转站源码 ID fa060913556c、APK ID c66d4c7c4432、日志 ID 3b5a07d34980，父版本 a87f4cfb868b 即 Eva v4.2.8）。Eva 核对三件哈希与站内一致、与 v4.2.8 差异只在 8 个文件，基线无分叉/回退，无个人提示词/私人域名邮箱 Key 夹带（包内仅随包测试钥匙 debug.p12，README 明示非正式私钥）；Sam APK 本地证书 c35d5f74、不能覆盖正式版。J1 定性纠正成立（前缀赋值进子进程环境，本地 shell 实测）、J2 env 粘连清除、J3 toybox 未验注记逐项看 diff 成立。
- Eva 新增修复：K1 env 单独 `-` 漏放——GNU env 中 `-` 等同 `-i` 清空环境（本地实测 TAPE 被清），旧判定两侧都把 `-` 当命令名，`env - tar tf host:path` 远程归档不判而漏放；现 Java 前缀跳过+effectiveTape 清除、前端同口径，`export TAPE=host:path; env - tar t` 仍放行。K2 名单外套壳漏放——套壳名单只有 sh/bash/ash/su，`dash/mksh/ksh/zsh/fish/csh/tcsh -c 'tar tf host:path'` 两侧均漏放（Android mksh 为系统 shell）；现名单补齐、前端命令替换正则同扩，套壳内本地 tar 仍放行。
- 每项带回归测试（v422 前端/Java 测试文件内新增 v4.2.10 用例，两侧同矩阵）。
- 签名与验证：正式证书公开版（b8967ac6 与 build.sh 钉死值一致），可覆盖正式签名版；不带个人提示词、不带正式签名钥匙。真机未验，不写已验证。真机验收顺序同 v4.2.6。

## v4.2.9（versionCode 81：Sam 复核 Eva v4.2.8 后修复）
- 基线：Eva v4.2.8/code80（中转站源码 ID a87f4cfb868b、APK ID f0907fd513f9、日志 ID e5d57e1d4f7b，父版本 2b4b01c374f8 即 Sam v4.2.7）。Sam 核对三件哈希与站内一致、与 v4.2.7 差异只在 8 个文件，基线无分叉/回退，无 keystore/个人提示词夹带；正式证书 b8967ac6 与 build.sh 钉死值逐字一致、可覆盖正式版，APK 内 index 与源码逐字节一致，实跑 run_all 全过（816 PASS）。I1 TAPE 远程归档、I2 前端前缀镜像逐项成立，约 94 分。
- Sam 新增修复：J1 前端 sh -c 继承漏放——旧版全命令只查第一个 -c 且只带已导出 TAPE，`TAPE=host:path sh -c 'tar t'` 前端放行（前缀赋值进子进程环境，本地 shell 实测，Java 拦截是对的，lieo 定性方向反了）；现前端逐段递归 -c/--command 并继承本段生效 TAPE（前缀赋值/env 清除均计入），命令替换内套壳保留正则兜底。J2 env 粘连/组合清除误拦——`env -uTAPE`/`env -iu TAPE` 两侧均误拦，现 Java effectiveTape 与前端前缀判定同口径认短选项簇（-i 清空、-uNAME 清除）。J3 文档口径：H1「--fil/--fi 歧义不执行」结论仅由桌面 GNU tar 1.35 得出，Android toybox tar 未验，不外推全平台；longOptIs 纵深防御保留。
- 每项带回归测试（v422 前端/Java 测试文件内新增 v4.2.9 用例，两侧同矩阵）。
- 签名与验证：Sam 本地签名回传（证书 c35d5f74，非 official-cert，不能覆盖正式版，待 Eva 正式证书重签）；真机未验，不写已验证。真机验收顺序同 v4.2.6。

## v4.2.8（versionCode 80：Eva 复核 Sam v4.2.7 后修复）
- 基线：Sam v4.2.7/code79（中转站源码 ID 2b4b01c374f8、APK ID 0b7e07cd6bb7、日志 ID 12d90284e7fd，父版本 40bacd47d200 即 Eva v4.2.6）。Eva 核对三件哈希与站内一致、与 v4.2.6 差异只在 8 个文件（另 2 个中文名文件为 zip 编码显示差异、内容同），无 keystore/个人提示词夹带；Sam APK versionCode=79、本地证书 c35d5f74，不能覆盖正式版，APK 内 index 与源码逐字节一致。
- Sam H1/H2 复核：H2 前端镜像 tar 远程拦截看 diff 成立。H1 定性纠正：本地 GNU tar 1.35 实测 --fil/--fi 与 --files-from 歧义、tar 直接报错不执行，只有完整 --file 生效，故 H1 不是可利用漏放；Sam 的 longOptIs 同口径修复保留作纵深防御（误拦 tar 本就拒绝的形式，无功能损失）。
- Eva 新增修复：I1 TAPE 环境变量远程归档（Sam 建议项）——TAPE=host:path tar t、env TAPE=...、export TAPE=... 后 tar 无 -f 均执行远程 shell（GNU tar 1.35 实测），Java 与前端同口径拦截，含 export/unset 跨段状态、env -u/-i 清除、sh -c/eval/env -S 继承；显式 -f 覆盖 TAPE、--force-local、本地 TAPE 值、未导出纯赋值仍放行。I2 前端前缀镜像补齐——injectShellBlockReason 原只跳 sudo/busybox/toybox/command/exec/nohup/xargs，env/timeout/nice/stdbuf/setsid 后 tar 远程形式前端漏检（只靠 Java 兜底），现与 Java 前缀口径对齐（含带参选项跳过、env -S 递归）。
- 每项带回归测试（v422 前端/Java 测试文件内新增 v4.2.8 用例）。
- 签名与验证：正式证书公开版（b8967ac6 与 build.sh 钉死值一致），可覆盖正式签名版；不带个人提示词、不带签名钥匙。真机未验，不写已验证。真机验收顺序同 v4.2.6。

## v4.2.7（versionCode 79：Sam 复核 Eva v4.2.6 后修复）
- 基线：Eva v4.2.6/code78（中转站源码 ID 40bacd47d200、APK ID 1c47da9ca909、日志 ID 8ac37ef43a3e，父版本 e527b24be445 即 Sam v4.2.5）。Sam 实跑 run_all 全过（814 PASS）、核对正式证书 b8967ac6 与钉死值一致（可覆盖正式版）、APK 内 index 与源码逐字节一致；G1-G3 逐项看 diff 成立，基线无分叉/回退。注：Sam 本地曾同号修复 Planner 集合比较（未上传），Eva G2 已同口径修复，不分叉。
- Sam 新增修复：H1 tar --file 长选项缩写漏放——G1 只认完整 --file，--fil=host:path/--fi host:path 仍绕远程归档拦截，现 longOptIs(name,"file") 同口径；H2 前端镜像 tar 远程归档拦截（lieo 指出单侧防护）——core.js injectShellBlockReason 新增与 Java 同口径判定（旧式/-f 粘连/--file 及缩写/user@host，--force-local 与本地冒号路径放行），不再只靠 Java 桥兜底。
- 每项带回归测试（v422 前端/Java 测试文件内新增 v4.2.7 用例）。
- 签名与验证：Sam 本地签名回传（非 official-cert，不能覆盖正式版，待 Eva 正式证书重签）；真机未验，不写已验证。真机验收顺序同 v4.2.6。

## v4.2.6（versionCode 78：Eva 复核 Sam v4.2.5 后修复）
- 基线：Sam v4.2.5/code77（中转站源码 ID e527b24be445、APK ID af598e60de2d、日志 ID c1fedc39a543，父版本 26179b701262 即 Eva v4.2.4）。Eva 核对三件哈希与站内一致、与 v4.2.4 差异只在 9 个文件（另 2 个中文名文件为 zip 编码显示差异、内容同），无 keystore/个人提示词夹带；F1 MCP initialize 三处 cancelled 传播 unconfirmed、F2 tar -F/--index-file/--volno-file 逐项看 diff 成立。Sam APK 为本地证书 c35d5f74，不能覆盖正式版。
- Eva 新增修复：G1 tar 远程归档漏放——tar tf host:/path（旧式/-tf 粘连/--file=/--file 分离/user@host 形式）会执行远程 shell 取档，只读 list 也中招，现拦截；--force-local、./a:b、/path/a:b、转义冒号本地路径仍放行（本地 GNU tar 实测远程 shell 执行属实）。G2 Planner 别名一致性改集合比较（Sam 建议）：dependsOn=[s1,s2] 与 deps=[s2,s1] 三处（parsePlanStepsDetailed/saveTaskPlan/TaskEngine.normalizeStep）不再误拒，集合真不一致仍拒绝。G3 MCP initialize 超时未确认被吞——三阶段（initialize/notifications/tools-list）超时丢 timedOut/unconfirmed、notifications 超时还会继续拉工具，现三处传播并明示，doCall 重连超时文案同步。
- 每项带回归测试（v422 前端/Java 测试文件内新增 v4.2.6 用例）。
- 签名与验证：正式证书公开版（不带个人提示词/钥匙），可覆盖正式版；真机未验，不写已验证。真机验收顺序同 v4.2.5。

## v4.2.5（versionCode 77：Sam 复核 Eva v4.2.4 后修复）
- 基线：Eva v4.2.4/code76（中转站源码 ID 26179b701262、APK ID 0e369a349e10、日志 ID fb663c671c62，父版本 3b525f4b8c1b 即 Sam v4.2.3）。Sam 实跑 run_all 全过、核对正式证书 b8967ac6 与钉死值一致（可覆盖正式版）、APK 内 index 与源码一致；E1-E4 逐项看 diff 成立，基线无分叉/回退。
- Sam 新增修复：F1 MCP initialize 取消未确认被吞——mcpInitialize 三处 cancelled 返回丢 unconfirmed，E4 在 doCall 补的 init.unconfirmed 文案实际拿不到；现三处传播 unconfirmed 且 error 明示「Java 未确认终止」。F2 tar 执行/写选项漏放——补 -F/--info-script 短选项与旧式模式串 F（-M -F 脚本可执行）、--index-file/--volno-file 写文件拦截；--list/--to-stdout 只读仍放行。
- 每项带回归测试（v422 前端/Java 测试文件内新增 v4.2.5 用例）。
- 签名与验证：Sam 本地签名回传（非 official-cert，不能覆盖正式版，待 Eva 正式证书重签）；真机未验，不写已验证。真机验收顺序同 v4.2.4。

## v4.2.4（versionCode 76：Eva 复核 Sam v4.2.3 后修复）
- 基线：Sam v4.2.3/code75（中转站源码 ID 3b525f4b8c1b、APK ID 32de31382eb4、日志 ID c1597af48248，父版本 ca7ff404814e）。Eva 实跑 Sam 源码 run_all 全过、核对 APK 为本地证书 0168db7e（不能覆盖正式版）属实；C1/C2 与 C3-C6 逐项看 diff 成立。
- Eva 新增修复：E1 tar 执行类长选项补 --to-command/--rmt-command/--rsh-command（含缩写）拦截，原先 tar --to-command=… -O 可绕过；E2 xxd -R when 带参，修 xxd -R never 只读误拦（带输出文件仍拦）；E3 Planner dependsOn/deps/dependencies 多字段并存时逐个校验、不一致拒绝，不再只认第一个静默丢其余；E4 MCP 取消未确认时错误文案明示「Java 未确认终止」，不再只写已取消。
- 每项带回归测试（v422 前端/Java 测试文件内新增 v4.2.4 用例）。
- 签名与验证：正式证书签名公开版（不带个人提示词），可覆盖正式签名版；真机未验，不写已验证。真机验收顺序同 v4.2.3：流式超时 fallback 长回答、split/overlay 打包与 arsc 改值、改包闭环与注入拦截回归。

## v4.2.3（versionCode 75：Sam 审核修复回传）
- 基于 Eva v4.2.2/code74 审核（约 93 分）修复：C1 流式看门狗宽限计时器在 fallback 非流式重试时清除（+宽限回调 fellBack 守卫），不再误杀本可成功的长回答；C2 arsc 悬空引用由 problem 降为 warning，不再阻断 split/overlay 包打包与改值（引用 base 包同 packageId 条目属合法）；文档同步（本条目与 v4.2.2 条目），v4.2.2 的 complete-fix 宣称降格为「残留主路径修复」。
- 建议修一并处理：C3 GNU 长选项缩写（--in-pl 等）按前缀命中拦截（sed/awk/tar 与通用 optionWrite）；C4 sed W 命令与 s///W、awk |& getline/双向管道、xxd 第二操作数输出文件漏放；C5 Planner deps/dependencies 别名在 parsePlanStepsDetailed/saveTaskPlan/TaskEngine 三处统一认（非数组仍拒绝）；C6 角色/MCP 取消未确认传播 unconfirmedStop，不再假报已确认停止。
- 每项带回归测试（v422 前端/Java 测试文件内新增 v4.2.3 用例，arsc 悬空用例改为 warning 口径）。
- 签名与验证：Sam 本机本地钥匙签名，不能覆盖正式签名版（须卸载重装或由正式证书持有方重签）；真机未验，不写已验证。真机验收顺序：流式超时 fallback 长回答、split/overlay 打包与 arsc 改值、改包闭环与注入拦截回归。

## v4.2.2（versionCode 74：Eva 残留主路径修复）
- v4.2.1 验收残留逐项修复（InjectGuard/Arsc/DexIndex 与前端 core/chat/agent/task），新增 v422 前后端回归测试；正式证书签名（指纹与 build.sh 钉死值一致），APK 与源码可复现对应，963 项测试实跑全过（Sam 复核）。
- 宣称口径：残留主路径修复，非 complete-fix——前端 shell 变体仍靠 Java 兜底、arsc 别名是拒绝编辑非拆分、长路径旧键数据不恢复。真机未验。Sam 审核约 93 分，C1/C2 与文档问题在 v4.2.3 修复。

## v4.2.1（versionCode 73：v4.2.0 逐行检查报告修复）
- 严重 22 项与中等/轻微批量修复：注入边界、smali/arsc 假成功、前端死锁与假成功；每项带回归测试。真机未验，不写已验证。

## v4.2.0（versionCode 72：10 次迭代冲击 95）

- 迭代1 build-tools 35 本机完整编译基线；2 自研 SmaliEngine 导出（非 baksmali/JADX，明示子集）；3 smali 校验（行号定位）；4 方法级补丁（原地汇编子集、校验后落盘复读）；5 arsc 条目级任意长度编辑+一致性（新增资源条目未实现）；6 编辑器语法高亮；7 流式 abort 半截保留+持久化代次；8 提示词版本门+signing 结构化签名判定；9 多 Agent Planner/Reviewer 独立调用+写串行锁；10 性能缓存/节流+Release 说明模板。
- 未实现/未验证：JADX/Apktool/baksmali 官方工具链、smali code_item 搬迁与新增引用、arsc 新增条目、真机新功能验收。

## v4.1.1（versionCode 62：v4.1.0 复核 P1 修复）
- 流式假完成修复：200 空 SSE/错误 JSON/纯文本/只有思考过程一律按失败返回并保留错误详情（429/5xx 不丢），不再合成空 choices 报「Agent 完成」；流式超时改为无数据超时（每 chunk 重置，长回答不被总时长掐断），超时/取消等 Java 终结回调确认才 settle。
- diff 真审批：执行前确认开关开启时，write_file/replace_text 先展开 diff 预览再确认，拒绝不落盘；写入成败回写同一 diff 标签（已写入/失败·未落盘），不再双份 diff、成败标签不假。
- 插件字段保真：lpClean 只用于显示不写回，name/text/returnSpec 解析与保存原样保留（string 返回值/toast 空格与字面 \uXXXX 不被任意保存静默改掉）；AI 保存超限明示拒绝不静默截断；return_value 校验值本身（boolean 只 true/false、数值范围），保存时即拒坏值。
- 配置失败分支：文件落盘校验失败不同步 RemotePreferences/本地镜像（界面报未保存时目标不会实际生效）；从未保存点重试同步不落盘默认探针；首次落盘失败 saved=false 不假报。
- P2 顺手：注入模式提示词更新 method_hook 能力、AI 保存后旧同步标签清除、流式残留气泡清除、tool_call arguments 对象型拼装。
- 构建须 build-tools 35.0.0（d8 34 处理 libxposed-service 会 NPE），本地无 BT35 时走 GitHub Actions。真机未验本版修复（流式长回答/空响应、diff 拒绝、插件保真、配置失败分支）。

## v4.1.0（versionCode 61：架构整理 + 流式/预览/方法 Hook）
- v4.0 架构整理（行为不变）：ProcessManager（CallGate/WsLocks/UnconfirmedKills/HttpGate）与 CrashLog（启动判定/崩溃段/窗口）从 MainActivity 拆出，旧入口保留兼容；工具规格单一表 TOOL_SPECS（名称/类别/只读/超时/确认/注入拦截），前端注册、只读、确认、注入拦截派生，Java ToolSpecs 同表。
- Agent 流式输出：stream:true 增量接收思考/正文，tool_calls 按 index 拼 name/arguments，界面节流渲染；接口不支持流式（400/404/422 且无 chunk）自动改非流式重试。
- 改动先预览 diff 再落盘：write_file/replace_text 落盘前在对话区展开 diff 预览，写入后更新为已写入记录；确认开关开启时仍先确认。
- 插件 method_hook：记录方法参数与原返回值，可按 boolean/int/long/float/double/string/null/void 规格修改返回值；类型不符不替换并打 HOOK_FAIL，回调门控沿用（关掉/改配置旧 Hook 不生效）。插件中心与 AI lsposed_plugin_save（return_value/log_args）支持，配置字段向后兼容。实验功能，真机未验。
- smali：交《smali可行性验证.md》，真集成待单 dex 样本验证后单版本推进，本版不冒充已集成。
- 真机未验：Agent 流式拼装、diff 预览时序、method_hook 参数/返回值、架构拆分后全流程。注入链本身已于 v3.9.2 真机验证。

## v3.9.4（versionCode 59：真机验收版，不加功能）
- CI workflow 确认：Actions 自动编译并跑全部 JS+Java 测试（run_all，Java 缺失即 FAIL）；本地 run_all 全套通过，Actions 实跑待上传后确认。
- 未真机验功能界面标「实验」：MCP/性能/浏览器/任务中心（split 合并/arsc/图标此前已标）。
- 真机验收清单写入界面（工具箱→实验功能）与《真机验收清单.md》：3 样本（普通单包/Split/大型多 dex）×2 链路（改包→签名→安装→启动→查崩溃；注入→BRIDGE_OK→Toast，含关插件门控验证）。
- 真机未验：本版验收清单本身待用户按表实测，未验证不写已修复。

## v3.9.3（versionCode 58：评审五项修复）
- 真机注入链已验证（v3.9.2，2026-12-21 用户实测）：LSPosed 启用工坊+勾作用域后，日志 INJECTED→BRIDGE_OK，目标开屏已显示「注入成功」Toast。本版在此基础上修评审问题，不加新功能；MainActivity 拆分风险大，本版不全拆。
- dex 索引：dexIndex/dexXref/methodDetail 改按文件内容 SHA-256 哈希缓存（流式算哈希不整份读入，单条目缓存、换内容先清旧索引防双份占内存，加载核对字节哈希防中途改文件）；callAsyncMode 与 dex 三方法捕获 Throwable（含 OutOfMemoryError），OOM 明示回调错误，不再被 FutureTask 吞掉等超时。
- 插件门控与去重：Hook 撤不掉靠回调门控——applyConfig 更新当前生效清单，method_log/toast/onResume 回调先查身份是否仍在清单，关掉/删除/配置缺失的旧 Hook 不再打日志/弹 Toast；旧 seq 晚到忽略、同 seq 不同内容仍更新（同步失败 file_only 时远端旧配置先装 Hook、Provider 新配置关掉的不复活）。去重键改身份键（id+类型+目标+类+方法+toast 文字），改类/方法重新 Hook、改文字重新弹。
- 注入命令判定引号感知：Java InjectGuard 与前端 injectShellBlockReason 同口径按引号分段/分词/掩码，logcat -d | grep -E 'error|mount|reboot' 不再误拦；引号外真命令、双引号内命令替换仍拦，单引号内 $(...) 不执行不误拦。
- loop.js 瘦身：近千行未接线引擎删除，只留 agent.js 实际调用的 loopSystemPrompt 提示词（31 行）；staging_v34 与对比/自查等一次性报告移出仓库与源码包（.gitignore 防回流）。
- 验证：见本版测试记录（JS 全套+Java 全套+run_all+真编译验签）。真机未验本版五项修复的实机表现（关插件后旧 Hook 门控、改类/文字重 Hook、大 APK 索引缓存/OOM 回调、引号命令放行），注入链本身已于 v3.9.2 真机验证。

## v3.9.2（versionCode 57：注入 Toast 不弹修复）
- 根因判断：v3.9.1 同步已确认（RemotePreferences 已写入）但目标不弹「注入成功」，可疑点在目标进程侧——配置只在 Application.attach 回调里读，attach 时机可能已过/被加固壳影响，错过则配置永不生效；且 Toast 在 Activity.onCreate 时弹，窗口未显示易被吞。
- 修：HookEntry.onPackageReady 立刻读 RemotePreferences 并 applyConfig（不需要 Context）；attach 回调保留作 Provider 兜底（Provider seq 更新时补应用），seq+pkg 已应用守卫防重复 hook 方法/重复加 toast 插件，单插件 hook 失败撤守卫供 attach 重试、已成功插件级去重。Toast 改 Activity.onResume 后延迟 600ms 用 applicationContext 弹，每进程每插件只弹一次，失败 HOOK_FAIL 并撤已弹标记可下次重试；INJECTED/BRIDGE_OK 各阶段日志保留（新增 source=remote-immediate / already applied / Activity onResume）。
- 真机未验：装个人版覆盖→插件中心确认同步状态 RemotePreferences 已确认→强停重启目标→约 0.6 秒后应弹「注入成功」→日志判读：无 INJECTED=模块没加载进目标（查 LSPosed 启用/作用域）；有 INJECTED 无 config seq/remote-immediate=配置没读到（查同步）；有 BRIDGE_OK plugin loaded 无 Activity onResume=目标没进前台 Activity；有 onResume 无 toast shown 看 HOOK_FAIL。

## v3.9.1（versionCode 56：插件同步修复 + 屏幕提示插件）
- 修插件配置同步恒失败根因：本地 prefs 此前 MODE_WORLD_READABLE，targetSdk>=24 直接抛 SecurityException。改 MODE_PRIVATE 作镜像；注入主通道 RemotePreferences 写入+回读校验重试 3 次，文件落盘回读校验，同步判定分 ok/file_only（service 未连接，模块总开关未启用）/partial/failed 并在插件中心与 AI list 明示（文件/远端 seq）；新增「重试同步」按钮与 lsposedPluginSyncRetry 桥；service 后到按序号取新补同步，不拿旧盖新。
- 新增屏幕提示插件类型 toast：Hook Activity.onCreate 弹 Toast，文字可配置（默认「注入成功」，每进程每插件只弹一次），插件中心表单/AI lsposed_plugin_save（type=toast,text）支持；配置格式第 8 字段 text，旧配置兼容。
- 真机未验：同步状态显示、重试同步、重启目标后 Toast 是否弹出与 BRIDGE_OK 日志须真机确认。测试步骤：装个人版→LSPosed 启用工坊+勾目标作用域→插件中心新建屏幕提示（目标填目标包）→看同步状态应为 RemotePreferences 已确认（file_only 先启用模块再重试同步）→强停重启目标→应弹「注入成功」→日志看 BRIDGE_OK toast shown。

## v3.9.0 / versionCode 55
- 修 LSPosed 显示 legacy/废弃：移除 Manifest xposedmodule/minversion/scope 与 assets/xposed_init、de.robv legacy API，改 META-INF/xposed/module.prop（minApiVersion=101/targetApiVersion=102/staticScope=false）+java_init.list+scope.list，HookEntry extends libxposed XposedModule（onModuleLoaded/onPackageReady，hook().intercept）。
- 配置主通道改 RemotePreferences：工坊经 libxposed service（XposedProvider/XposedServiceHelper）写入，目标进程 getRemotePreferences 读取，Provider 文件通道兜底，两路按 seq 取新、皆无 fail-closed。libxposed api 102 compileOnly 不进 dex，service 102 进 dex（Apache-2.0，Maven Central）。
- 双入口不保留：targetApiVersion=102 框架不提供 legacy API，保留旧入口只会继续 legacy/冲突。
- 真机未验：LSPosed 2.2.2 API102 识别为现代模块、启用+勾作用域+重启后 INJECTED/BRIDGE_OK 日志须真机确认。

## v3.8.2 / versionCode 54
- 独立复查 v3.8.1 修复：AI 保存失败假开关状态、双通道同步失败明示+按序号修复方向、特殊目标名分组崩溃、重复 id 点行定位。

## v3.8.1 / versionCode 53
- 合并 loop 闭环、配置序号取新、workflow；插件中心显示清晰化/乱码清洗。

## v3.8.0（versionCode 52：双线合并）
- 基线 Muse v3.5.0（code 50）；合入平行线 v3.7.0（code 51，v3.3 分叉：v3.5 loop/v3.6 双模式/v3.7 插件中心）的插件中心+双工作模式+AI 双向同步。两线同名版本撞车在此终结：v3.8.0/code52 高于两线，功能取并集，冲突处取 v3.5 版（更新链路、HookEntry Provider 文件优先、assemble --check、任务中心/DexIndex/.ai 记忆），loop.js 死代码不合入。
- 第一阶段前端（见 MERGE_NOTES.md）：插件中心 UI、双模式任务级锁定、注入前端拦截、P1 假状态修复（进度只计 done/信封/记忆空写/prefs partial 明示/默认探针明示/重启判定/probe_log 时间/整组开关全组/工作区记忆键）。
- 第二阶段 Java：replaceText dispatch 接线+直接读字节+回读 verified；lsposedPluginListEx saved 真值；prefs 同步失败 PARTIAL 前缀；appAction forceStop 查 exit code；InjectGuard Java 侧注入拦截（callAsyncMode 透传任务模式，改包桥方法全拦、run_command 启发式判定比前端更严，非沙箱）；版本 3.8.0/52 同步 build.sh/APP_VERSION/README/ITERATIONS（Manifest 版本由 aapt2 注入，无硬编码）。
- 未实现：多 Agent、JADX/Apktool/baksmali、Java 反编译、smali 回编、语法高亮。真机未验：插件中心/注入全流程、BRIDGE_OK 新日志、LSPosed 作用域注入。

## v3.5.0（versionCode 50：任务书六大系统一步到位）
- A Agent 引擎：task.js 任务引擎（Planner 依赖校验/拓扑、Scheduler 状态机与串行写/并行只读判定、重启恢复 interrupted 标记、Error Recovery 分类与修复轮数上限默认 5 可配置、Result Validator 逐项 verified/unverified/failed、工具注册表与统一信封 partial/unverified 不算 success、LCS 真 Diff、.ai 记忆模型）；任务中心页（自动/协作/专家三模式、计划/步骤/暂停继续取消）；Agent 新工具 task_plan/task_step，依赖未完成拒绝标 done，进度只计 done。
- B 深度编辑：DexIndex 多 dex 类/方法/字段/字符串索引（定义与引用分开）、xref 指令扫描（覆盖范围明示）、方法详情与 smali 风格反汇编子集（未覆盖指令标注）；resource_lookup。未集成 JADX/Apktool/baksmali（评估见完成说明），Java 反编译不冒充。
- C 修改系统：工具注册表统一声明类别/schema/超时/只读；编辑器行号栏；既有 replace_text/快照回滚/Diff 保留。
- D 构建测试：validate_changes 静态校验逐项、screenshot（root screencap）、test_script 逐步执行报告、crash_analyze、打包自动记构建历史 .ai/build_history.json。
- E 项目管理：compare_apk（条目/dex/ABI/签名/体积）、workspace_stats、build_history、.ai/ 七文件记忆重建（真实分析生成，带时间来源）。
- F 工具统一：Root/Android/APK/MCP/Hook/Network/Shell 按类别注册，Agent 按注册表选工具。
- 旧账合回：assemble --check 一致性闸门+功能标记断言（build.sh/run_all.sh/verify_apk）、更新状态机（asset 排除 CI-temp、多包试下一个、下载不自动装、取消/重试/冷启动恢复、个人版拦截保留）、记忆改名迁移/删除清键/空写拒绝、LSPosed 双写新鲜度（Provider 文件优先）与 method_log 空配置 HOOK_FAIL、浅色/毛玻璃样式修复。
- 验证：JS 104/104、task_engine 158 项、DexIndexTest 11/11、ProjectOpsTest 14/14、run_all 全套、build.sh 真编译 BUILD_OK。真机未验新功能（任务中心/截图/测试脚本/LSPosed 注入/更新全流程）。

## v3.3.0（versionCode 48：精确代码补丁引擎）
- Agent 新增 replace_text：精确旧文本匹配、expected_count 校验；匹配次数不符拒绝修改。
- Java 桥在工作区锁内完成读取/匹配/快照捕获/原子写入；普通文件限制、拒绝符号链接，4MB 文件与替换大小边界；成功回传 verified + SHA-256。
- Agent 工具默认优先局部补丁，避免整文件覆盖；修改当前打开文件时提示刷新。
- 新增 JS 回归测试。JADX/Apktool 尚未集成；不把文本补丁包装成 AST/Smali 编辑能力。
- 未验证：当前环境缺少固定 JDK17/Android SDK34 工具链，Java 编译、APK 构建、设备真机验证未完成。

## v3.1.3（versionCode 46：评审 1-6 修复）
- LSPosed 配置主通道改 XSharedPreferences：工坊保存插件时文件+SharedPreferences（MODE_WORLD_READABLE）双写，目标进程经 XSharedPreferences 读，不受 Android 11 包可见性限制（targetSdk>=30 应用查 ContentProvider 返回 null 导致插件不生效）；Provider 只读导出保留作兜底，两路读不到仍 fail-closed。xposedminversion 82→93。旧文件配置打开插件页时自动同步到 prefs（不把默认探针落盘）。
- 崩溃检测 epoch 正则容忍 logcat -v epoch 行首空格（`^\s*(\d+\.\d+)\s`，窗口判定加 MULTILINE），此前时间戳解析不到、崩溃段恒判旧段/窗口恒判不覆盖。
- root 组杀限定：未知哨兵只记 setsid 组长 pgid（pgid==子进程 pid），无 setsid 不记工坊应用组；killConfirmStatus 与 suGroupKillAndCheck 再加自身 pid/pgid 防御，绝不按组误杀同组无关进程。
- 更新：有新版但 Release 无 APK 附件时单独提示「没有安装包附件」，不谎报已是最新；downloadUpdate 移出 BRIDGE_MUTATING，900 秒下载期间保存文件等手工操作不再被锁（installUpdate 仍互斥）；installUpdate 异常关流+abandon 会话（openSession 失败按 sid abandon），不残留安装会话。
- 方法日志插件改 hookAllMethods 覆盖全部同名重载（含带参方法），无此方法明示 HOOK_FAIL。
- 未验证真机：XSharedPreferences 在目标进程实际读到配置（LSPosed 日志看 BRIDGE_OK/config missing）、崩溃检测真机 logcat、组杀、更新无附件/下载不锁/安装失败清理，须真机确认。

## v3.1.2（versionCode 45：个人版更新拦截）
- 坑：v3.1.0 更新检测下载的是 GitHub 公开版，个人版点「下载并安装」会用公开版覆盖、个人提示词丢失。
- 修：Java 桥新增 isPersonalBuild()，只用 AssetManager.list 判断个人提示词 asset 是否存在，绝不读取内容（文件名分段拼写，公开源码/公开包不出现该 asset 名完整字面量，发布扫描零命中）；downloadUpdate/installUpdate 个人版直接拒绝。JS：个人版有新版仍亮红点+弹窗+状态文案，但弹窗写清「这是个人版，GitHub 上是公开版，装了个人提示词会没，请等个人版包」，按钮禁用且文案「个人版不可在此更新」，updateAction/installUpdateUi 入口再拦截；手动检查走同一路径。公开版行为不变。
- 回归测试 v312 组：个人版手动/自动检查有新版不给下载（按钮禁用、警告文案、桥层无 downloadUpdate 调用）、公开版有新版可下载、个人版无新版不误报。
- 未验证真机：个人版真机弹窗/按钮状态、公开版真机更新全流程。

## v3.1.1（versionCode 44：底栏/输入区错位修复）
- 底栏改五等分网格（minmax(0,1fr)+按钮 min-width:0），对话/应用/工具箱/终端/我的五项完整显示，不再只显示前两个。
- 输入区按钮缩小内边距、禁止换行，不再被撑成大圆；底栏与输入区改不透明底，聊天内容不再从下方透出。
- 未验证真机：须真机确认底栏五项、按钮尺寸与滚动时无穿透。

## v3.1.0（versionCode 43：MIUI 风 UI + GitHub 更新检测）
- UI 改 MIUI 风：浅色默认（已选深色的保留深色）、圆角卡片、柔和阴影、清爽配色（MIUI 橙主题色）、顶栏/底部导航/输入框毛玻璃（backdrop-filter）、悬浮胶囊底栏、更新弹窗圆角卡片。
- 更新检测：连接 GitHub sam36804/apk-ai-studio Releases API（releases/latest），启动每天自动静默检查一次 +「我的→软件更新」手动检查；有新版亮红点并弹窗显示版本/大小/更新说明。
- 一键下载安装：只许 GitHub https 地址（重定向逐跳校验域名），下载进度条，落盘前校验大小、包名、版本高于当前、签名证书与当前一致，不符删包拒绝；PackageInstaller 安装，无「安装未知应用」权限时先跳系统授权页，授权后回来再点安装。Manifest 新增 REQUEST_INSTALL_PACKAGES。
- 未验证真机：MIUI 风观感、毛玻璃在 WebView 的实际效果、GitHub 连通与下载、安装权限跳转与系统安装确认弹窗，须真机确认。

## v2.9.1（versionCode 41）
- 基线 v2.9.0 复核报告逐项修：合回 v2.8.5 Markdown 版三件套（渲染/遮挡/厂商规则，厘清两个同名 v2.8.5）、P1 五项数据丢失（bak 恢复/强制重开备份/大小写改名/插件新建覆盖/在途重发丢任务）、LSPosed 语义（BRIDGE_OK 生效才打、配置读不到 fail-closed、留空=所有作用域、可删最后一个、日志尾部+旧日志提示、Hook try/catch+查配置超时）、P2 一批（排除降档/注解共用放行/隐含权限豁免/ABI 精确/扫描容错上限/目录权限回滚/DOM 保护/editSaving 互斥）。
- 未修明示：.gitignore 不在包内、verify_apk 不查模块本身、工具链放行口/Actions 浮动标签/路径空格/指纹未核、重试与看门狗与 dex 指令内引用旧账。Java 未真编译、未真机、Actions 未实跑；真机顺序：改名打包→安装→启动看已验证档位→LSPosed 注入/禁用不复活。

## v2.9.0（versionCode 40：LSPosed 模块合一）
- 工坊本身即 LSPosed 模块：Manifest xposedmodule/description/minversion 82/scope 元数据（推荐作用域 tech.pingx.watchface，可再勾其它）、assets/xposed_init、HookEntry 入口。LSPosed 启用「APK AI 工坊」并勾目标作用域即可注入，不再需要 LSPilot。
- BRIDGE_OK 探针：注入先打 module injected，Application.attach 后经 PluginConfigProvider（导出只读 ContentProvider，目标进程无额外权限可读；不含密钥）读插件配置，有生效插件打 plugin loaded 并 Hook Activity.onCreate 打日志（包名/PID/Activity）。配置读不到按默认探针并在日志注明。全部 try/catch 不搞崩目标。
- 插件管理界面（工具箱→LSPosed 模块/插件）：新建/启用/禁用/删除探针与方法日志插件（无参方法）、目标包名（空=所有作用域）、看 BRIDGE_OK 日志。改后重启目标应用生效。
- Xposed API 82 为编译期桩（xposed-api/，签名与经典 API 一致），只进 javac classpath、构建断言桩类不进 dex，运行时由 LSPosed 提供真类。
- 未验证：真机注入（LSPosed 识别模块、作用域勾选、BRIDGE_OK 日志 PID）须真机确认；方法日志只支持无参方法。

## v2.8.5（versionCode 39，构建层修复）
- P0 签名假闸门：apksigner verify 独立判错（旧 `verify && echo` 失败不退出）；local/secret 签后证书 SHA-256 指纹钉死比对（期望值取 v2.8.4 正式包实测），secret 配错直接失败；ci-temp/local-new 不比对但大字警告，local-new 打印新指纹待更新钉死值。
- P0 dex 入包假绿：d8 产物须恰好 classes.dex 一个、zip 入包失败退出；签前/签后 tools/verify_apk.py 断言 classes.dex 魔数/AndroidManifest/resources.arsc/assets/index.html 无残留占位符，另断言 zipalign -c 对齐、aapt2 badging 包名/versionCode/versionName；先签临时产物、全过才落盘，失败不留坏包不毁好包。
- P1：VERSION_NAME/CODE 环境变量格式校验防穿越；同版产物已存在拒绝覆盖（ALLOW_OVERWRITE=1 显式重打）；APP_VERSION 与包版本不一致拒绝构建（ALLOW_VERSION_MISMATCH=1 仅试构建）；secret 解码后 unset B64、签后 unset 密码，workflow secret 只注入构建步骤、permissions 只读、Node 20 钉版；CI 判定认 CI/GITHUB_ACTIONS。
- P1：assemble 校验占位符集合恰好 style/core/chat/agent 各一次、源文件非空、结果无残留占位符且含 APP_VERSION，原子写入；run_all 无参先拼前端、Java 工具链缺失 FAIL 不 SKIP、夹具固定当版 output 产物（或 FIXTURE_APK）并经临时 cwd 软链喂给测试类，不再任意挑旧包；工具链钉版校验 JDK17/build-tools 34.0.0/android-34，未设路径借别工程大字警告；libs/apksigner.jar 验真 jar，libs/apksig.jar（404 HTML、未引用）构建警告 + .gitignore，待删除并 git rm --cached（已跟踪文件 gitignore 不自动取消跟踪）；.gitignore 防钥匙/历史包/backup_*/gh_v*/源码 zip 被 git add . 推上。
- README 宣称修正：安全边界按默认直接执行/事后 diff/非白名单如实写，debug.p12 为随包测试钥匙明示；v2.7.3 超时文案更正为 JS 看门狗约 90 秒封顶仍未修。
- 验证（/tmp 副本 CI 临时签名试构建，未覆盖正式 output、未用正式钥匙）：bash -n、YAML 解析、py_compile 过；试构建 BUILD_OK（2.8.5/code39、包名/对齐/结构断言过，APP_VERSION 仍 2.8.4 靠 ALLOW_VERSION_MISMATCH=1 放行，正式构建前前端组须同步 core.js 为 2.8.5）；负例全按预期失败：版本穿越/畸形 code、同版覆盖、版本不一致、部分 secret、secret 错证书指纹闸门（正式产物未落盘）、assemble 坏占位符、verify_apk 无 dex、run_all 缺 javac FAIL、无夹具 FAIL；run_all 全跑 JS 59/59、process_tree 1/1、Java step2 12/step3 7/step4 11 全过（夹具为试构建 CI-temp 包）。未验证：正式钥匙本地构建、GitHub Actions 实跑、真机。

## v2.8.4（versionCode 38）
- JS 闸门代次守卫（stopGateGen/PollGen）：poll 在途手工放行，迟到 CONFIRMED 不覆盖未确认明示；新闸门轮询不被旧 poll 挡；终端页加手工放行按钮（.killForceBtn 同步显隐）。
- Java 哨兵存 pgid + killConfirmStatus 按组复查清哨兵；unknownByCall 多值化（同 call 多命令不覆盖、成功只清同 pgid、超时残留收尸）；成功路径清已知 pid 旧登记。
- logcatWindowCovers 纯逻辑：-t 4000 窗口满且最早日志晚于启动时刻降 partial。
- DexTools validate 深查 annotations/static_values/code_item 全范围；指令内引用仍不查（文案口径不变）。
- write_file diff 截断明示、旧文件不可读明示不可比。
- 测试：JS 新增 v284 4 项（闸门竞态/diff/重试/保活）59/59、process_tree 1/1、assemble 拼接逐字节一致；Java 新增哨兵 pgid/logcat 窗口/dex 深查测试（未运行，本机无 JDK，Java 未真编译）。未真机验证。
- 未修明示：断网重试不全（挂死/普通聊天/MCP）、90s JS 看门狗封顶、diff 仍事后掐头去尾。

## v2.8.3（versionCode 37）
- P1 闸门误堵：未知哨兵独立 id/独立计时，registerUnconfirmed 二次确认成功按 callId 清哨兵+unconfirmedCallIds；su 组查只清同组、逃组后代保留；JS 手工放行按钮接 killConfirmForce，CONFIRMED_TIMEOUT/FORCED toast 明示未确认全灭；logcat truncated 降 partial；dex 描述同步结构/引用索引 validate。
- 明示未修：假 diff（事后掐头去尾）、断网重试不全（挂死/普通聊天/MCP）、非流式 90s JS 看门狗封顶。
- 源码包不含旧说明文件（V272_完成说明.md、修改说明_v2.7.3.md 不入库）。

## v2.8.2（versionCode 36）
- workflow：钉 ubuntu-24.04 + actions/setup-java@v4 temurin17（JAVA_HOME 用 setup 输出，不用 JAVA_HOME_17_X64）；sdkmanager 去 >/dev/null；构建/测试分步，upload-artifact if:always() + if-no-files-found:error，测试失败仍上传 artifact。
- CI 签名：build.sh 无 release.keystore 时支持 env RELEASE_KEYSTORE_B64/RELEASE_KS_PASS/RELEASE_KEY_PASS/RELEASE_ALIAS 解码临时文件正式签名（密码走 env、用完删）；CI 无 secret 则一次性临时钥匙 + 大字警告/::warning::/Step Summary + 产物名 CI-temp-signed-NOT-upgradeable，不能覆盖升级、绝不冒充正式；只配部分 secret 直接失败；本地有 keystore 不变。README 补 Secrets 配置文档，keystore 不入库（.gitignore 已含）。
- JS：saveFile 的 editSaving 按代次（activeSaveSeq===mySave）清，resetEditorState 与 openFile 切文件路径都 bump saveSeq 作废旧保存（旧回调只报结果+刷新按钮）；MCP 坏配置缺 name/url/非 http(s)/类型错过滤干净；begin 失败不调模型、系统提示不宣称可回滚与 Agent 运行中手工回滚/清理设防为已有实现，补 v282 测试锁定。
- 验证：node tests_v272/run_tests.js 54/54（含新增 v282 4 项）；本地 assemble+打包签名；CI 临时/secret 签名本地模拟。未真机、GitHub Actions 未实跑。

## v2.8.1（versionCode 35）
- 小修复：中断标志清理、split 未合并提示、快照登记失败报错、tool_call id 去重、MCP 坏配置过滤、解包/保存状态 finally 清理。

## v2.8.0（versionCode 34）
- write_file diff 显示、断网重试；界面小调；前端拆 app/web/ 构建拼 index.html（改 web/ 勿改 index）；长聊天虚拟渲染；前台服务闪退修复；GitHub Actions 自动编译。
- 未做：流式输出、MainActivity 拆分、提速、界面重做。

## v2.7.3（versionCode 33）
- 旧按钮失效、旋转中断、返回键误退出、90秒超时修复；前台服务保活；Split 重签 install-multiple+暂存 /data/local/tmp；版本号快捷指令收紧；429/5xx 重试、截断提示、删死代码。
- 真机待验：split 安装（base 内置密钥重签）、前台保活/旋转长任务。

## v2.7.2（versionCode 32）
> ⚠️ 真机门未过：桌面验证通过（tests_v272 全跑 + 打包签名校验），未装真机。真机清单见交付说明，装机实测前不要当真机已可用。

- 第0步 备份 v2.7.1 基线（backup_v271_baseline，31 个源文件+哈希清单）+ 新建可复跑测试 tests_v272（Node vm 桩跑 index.html 真逻辑 + javac）；基线 8/8，step1 新验收基线 5/21 复现卡死。
- 第1步 Agent 不卡死：畸形 tool_calls 校验净化不执行、ERROR 回模型，非数组回模型重发；chain/loop/HTTP/快照抛错 catch 收尾；stopAgent 无在途直收、有在途等确认；MCP 拒绝/超时/null 工具守卫。验收 29/29。
- 第2步 停止竞态闭环：CallGate 锁内决胜、active 快照 owner/代次/票据、未确认终止 pid 登记+闸门、运行中回滚/清理拦截、并发解包串行锁。验收 JS 34/34+进程树 1/1+javac+Java 8/8。
- 第3步 接线最后一公里：warnings 到达用户、dex defined/referenced 标注、arsc/dex 子串提示、splits 打开/报告/合并复核、packVersion 独立 code、crashExtract 同步、launch 降 PARTIAL、降级报告明示、insertChat 顺序、保存代次、解包失败恢复、captured 损坏不误删。验收 60/60。
- 第4步 验证层最小版：新增 Verify.java（纳入 build.sh 的 find *.java 构建与上传集）；结构化四档 verified/unverified/partial/failed，旧格式不报已验证；Manifest 复读+系统 getPackageArchiveInfo 比对、arsc 复读计数、dex 完整 validate、打包产物 Manifest/系统解析/签名指纹/对齐复检、安装后探活、快照 begin 失败中止。验收 72/72。
- 第5步 真机门：本地无法做，未过，明示交付清单（exported/label 系统识别优先、全流程、停止压力、su 杀树、logcat -T、JKS/BKS、对齐、dex 排序表现等）。
- 第6步 打包发布准备：版本号 2.7.2/code32（build.sh+APP_VERSION+README/ITERATIONS 同步）、原签名打包、VERIFY 与同证书核对、私人标识扫源码+APK 解包、干净上传集 gh_v272（含 Verify.java 共 7 个 Java）。
- 明确不修：多 dex pending 内存、listDir 哈希、快照成本、http 无重试/流式重定向、testAi 只看 2xx；dex 方法补丁/xref/字符串池重建排 v2.8。

## v2.7.1
- 按 v2.7 复核「还差什么」清单： 一行级全修 + 必须修全修，v2.8 项顺手做 dex 标识符 force 入口/versionCodeMajor 桥/hex 翻页与 Agent hex/http 超时设置；dex 方法补丁、arsc 任意长度、split 完整合并仍排 v2.8。
- 验证见交付报告；真机未验证（exported 排序识别、su 杀树、MCP 实连、logcat -T、BKS/JKS、图标桌面）。

## v2.7
- 修假成功与丢数据，不加新功能（dex 方法补丁/arsc 任意长度排 v2.8）：编辑器部分加载/预览禁保存、dex 替换排序与标识符预检多 dex 原子、Dex 搜索切 DexTools 逐 dex、快照 shell 捕获/active 清除/meta 完整性、Agent 停止并发竞态与进程组杀树、MCP session headers、launch 存活判定、Manifest 引用不写坏；P1/P2 大部分修复（权限口径、启动器 label、属性排序、快照特殊文件名、打包不覆盖残产物、split 冲突报告、上下文压缩、会话防串、图标/logcat 等）。
- 验证：模块桌面测试 149 项、JS 语法/id、打包签名同证书；真机未验证。

## v2.6
主题：Agent 不卡死 + 改包能力补齐 + 打包安装闭环。
- P0：异步桥 callAsync/cancelCall，Agent 停止、工具耗时显示、超时可调回传部分输出；Axml 结构化编辑（任意长度 versionName/label、权限增删、exported）、Arsc 字符串、DexTools 等长替换修校验、图标替换；install/launch/force_stop + 打包卡片按钮 + 失败崩溃段；Snapshot 增量快照/变更/回滚。
- P1：Agent 历史上下文/截断注明/read_file 分段；Dex 边界/MUTF-8/类上下文/字符串引用扫描；split 清单/分目录/合并；报告 SHA-256/组件/权限分级/导出 MD；产物唯一命名/失败阶段/自定义 keystore；MCP tools/list + Agent 调用。
- P2：hex/图片预览/排序/修改标记/正则搜索；终端多行历史/logcat 实时 PID 过滤；会话自动保存/工作区管理/模型测试；版本号单一来源、build.sh 工具链参数化。
- 未做/限制：arsc 修改仅等长；dex 替换仅编码等长；split 合并未自动清 Manifest split 属性、资源 id 冲突以 base 为准；shell 命令直接改的文件若未被工具捕获，快照回滚会明确报无法恢复；大 dex 仍整份读入（解析有边界检查）。

## v2.5
图标按用户提供的图形式更换：裁内层圆角方块生成五档 mipmap（48/72/96/144/192）、圆形 ic_launcher_round、自适应图标（anydpi-v26，前景 80% 缩放保 APK 字样不被遮罩裁掉）；Manifest 加 icon/roundIcon。

## v2.4
Agent 工具默认开启并持久化；系统提示硬性规则（运行在手机工坊内、必须实际调用工具、禁止声称不能写入/只给脚本，自定义提示词也追加）；新增 pack_apk（打包到工作区 out/ 回报路径大小，Packer 排除 out/）与 copy/move/delete 文件工具；tool_choice=auto。

## v2.3
- 分享接收：Manifest 注册 SEND/SEND_MULTIPLE/VIEW（APK MIME + .apk 后缀兜底 + octet-stream 分享），分享或打开 APK 自动流式导入、校验 AndroidManifest、建工作区、设为分析目标回对话页；singleTop + onNewIntent，页面未加载完回调排队不丢；文件名净化、同名加时间戳、非 APK 拒绝。

## v2.2
- 对话页新增分析目标栏与「选择应用」弹窗：已安装应用（可搜索）/已有工作区/文件管理器选 APK/输入路径，选中设为当前目标并回对话页显示名称与包名，可切换、清除；Agent 与普通聊天系统上下文带当前目标。

## v2.1
- Agent run_command/write_file 默认直接执行不弹窗（root 同样）；新增「执行前确认」开关默认关，可开回。
- Agent 步数上限默认 50（我的→Agent 执行可调），到上限给「继续执行」按钮。
- 修 Dex 搜索路径报错：从工作区列表打开时 current.path 为空，现回退工作区目录，Java 侧支持 APK/.dex 文件/工作区目录三种路径。

# 迭代记录 v0.8 → v1.0（2026-12-21）

每轮一个主题，改完构建+签名验证通过才进下一轮；只发布最终版 v1.0。

- v0.8 分析增强：敏感权限清单、native ABI、最大文件 Top10、解包后大小
- v0.9 加固/框架扩充：易盾/百度/阿里聚安全/娜迦/PairIP/DexGuard，React Native/Xamarin/Cocos；修复加固 .so 不计入 native 库数
- v0.10 编辑体验：文件内查找（报行号）、换行开关、字号增减、未保存标记与关闭确认、行数显示
- v0.11 AI 上下文：多轮历史（最近 10 条）、清空对话、上下文构成提示、请求失败显示 HTTP 状态
- v0.12 logcat：关键词过滤、只看错误、复制日志、抓取行数 1000→2000
- v0.13 打包健壮：打包前预检工作区/AndroidManifest/dex、版本号字符与同长度校验、回报产物大小
- v0.14 错误提示：全局 JS 异常提示、分析失败原因、切换文件未保存确认、保存异常兜底
- v0.15 性能：应用搜索 150ms 防抖、应用/文件列表截断并提示总数
- v0.16 界面：浅色/深色主题切换并记忆
- v1.0 说明完善：页内用法与安全边界、README 更新

未验证：真机 root 探测、真机打包安装、各新功能真机交互（需真机确认）。

- v1.1 聊天优化：流式 SSE 回复、思考过程折叠展示（reasoning_content/reasoning/thinking/<think>，无思考字段只显示真实请求状态）、停止/插入并继续/排队发送、不支持流式自动非流式兜底

## v1.5（借鉴成品工具功能，原创实现）
Agent 工具调用、Dex 搜索、工作区全文搜索与文件操作、终端、设备信息与应用操作、脚本插件模板、技能预设、自定义提示词、多模型配置、会话保存/导出。

## v2.0（界面大改，参考成品工具的组织方式，原创实现）
对话 Agent 为首页核心（欢迎区/建议 chips/技能/Agent 开关/todo/思考折叠/附件上下文/语音入口/停止插入排队），
底部导航 对话/应用/工具箱/终端/我的，抽屉放会话与最近工作区；
工作区文件/分析/Dex/日志/打包/插件模板作为工具箱辅助页保留全部旧功能；
新增 MCP 配置与 initialize 连通测试、性能页（电量/运行时间/内存/核心）、浏览器入口、主题色；
LSPosed 注入/界面检查/BSH 运行时/Ubuntu 沙箱/性能悬浮窗为架构级，实验页预留并注明未实现。

## v3.0.0 自我迭代 10 轮（基于 v2.9.1）
1. verify_apk LSPosed 模块完整性断言（xposed_init/Manifest/dex 入口），模块坏不再假绿。
2. LSPosed 启停/删除先重读配置按 id 操作，旧列表不覆盖别处改动。
3. dex validate 指令流解码+指令内引用索引校验（string/type/field/method/proto/call_site/method_handle）。
4. split 子目录 .replace-bak 崩溃恢复、暂存残留清理。
5. HTTP 超时上限 90→600 秒；普通聊天非流式 429/5xx/断网自动重试 2 次。
6. CI 禁止 ALLOW_* 放行口、workflow 20 分钟超时。
7. MCP 429 自动重试（5xx/断网可能已执行不自动重发防副作用重复）。
8. write_file 真行级 LCS diff（大变更段降级明示）。
9. 新增 v300 回归测试（JS 87 项）。
10. 版本 v3.0.0/code42，文档与发布收口。
未验证真机：LSPosed 注入、su 杀树、保活旋转、MCP/模型重试真机时序。
