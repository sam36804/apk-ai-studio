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

## v4.2.1（versionCode 73）
逐行检查报告修复版，详见 ITERATIONS.md。

## v4.2.0（versionCode 72：10 次迭代冲击 95）

- 迭代1 build-tools 35 本机完整编译基线；2 自研 SmaliEngine 导出（非 baksmali/JADX，明示子集）；3 smali 校验（行号定位）；4 方法级补丁（原地汇编子集、校验后落盘复读）；5 arsc 条目级任意长度编辑+一致性（新增资源条目未实现）；6 编辑器语法高亮；7 流式 abort 半截保留+持久化代次；8 提示词版本门+signing 结构化签名判定；9 多 Agent Planner/Reviewer 独立调用+写串行锁；10 性能缓存/节流+Release 说明模板。
- 未实现/未验证：JADX/Apktool/baksmali 官方工具链、smali code_item 搬迁与新增引用、arsc 新增条目、真机新功能验收。

# APK AI 工坊

在已 root 的安卓手机上运行的 APK 分析与修改工具：文件管理器 + 工作区形态，
选定一个 APK 后解包浏览、编辑文件、生成分析报告（含加固识别），
接入自有 AI 接口聊天辅助分析，并可本地重打包、测试签名。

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

## v3.9.0（versionCode 55：现代 LSPosed API 迁移）
- 修 LSPosed 显示 legacy/废弃：移除 Manifest xposedmodule/minversion/scope 与 assets/xposed_init、de.robv legacy API，改 META-INF/xposed/module.prop（minApiVersion=101/targetApiVersion=102/staticScope=false）+java_init.list+scope.list，HookEntry extends libxposed XposedModule（onModuleLoaded/onPackageReady，hook().intercept）。
- 配置主通道改 RemotePreferences：工坊经 libxposed service（XposedProvider/XposedServiceHelper）写入，目标进程 getRemotePreferences 读取，Provider 文件通道兜底，两路按 seq 取新、皆无 fail-closed。libxposed api 102 compileOnly 不进 dex，service 102 进 dex（Apache-2.0，Maven Central）。
- 双入口不保留：targetApiVersion=102 框架不提供 legacy API，保留旧入口只会继续 legacy/冲突。
- 真机未验：LSPosed 2.2.2 API102 识别为现代模块、启用+勾作用域+重启后 INJECTED/BRIDGE_OK 日志须真机确认。

## v3.8.2（versionCode 54：v3.8.1 独立复查修复）
- 修 AI 保存插件失败后插件中心仍显示未保存的新开关状态（假已关闭）：保存失败按文件真值刷新。
- 修打开插件中心时双通道同步失败不提示：首次落盘/列表修复 prefs 同步失败明示警告（统计行+AI list），修复方向按配置序号取新，不拿旧文件覆盖较新 prefs。
- 插件分组对 __proto__/constructor 等特殊目标名不再渲染崩溃；重复 id 时点哪行改哪行。
- 真机未验：插件中心显示、开关重启生效、BRIDGE_OK。

## v3.8.1（versionCode 53：合并 loop 闭环 + 插件中心显示修复）
- 以 v3.8.0 为基线合入 loop.js 自主闭环（改包模式系统提示）、HookEntry/PluginConfig 配置序号取新（双通道比 seq，关掉的插件不靠旧 prefs 复活；首次打开插件中心默认探针落盘）、.github workflow 保留。
- 插件中心显示修复：分组标明「目标应用」，每行序号+插件名+管理目标+类型，类/方法分行，字面 unicode 解码、替换符/控制符清洗，空名兜底带目标；AI 列表同步标明管理目标。
- 真机未验：插件中心显示、开关重启生效、BRIDGE_OK。

## v3.8.0（versionCode 52：v3.5 线与 v3.7 线合并版）
- **分叉史厘清**：此前有两条平行线——Muse v3.5.0 线（code 50，任务中心/DexIndex/xref/.ai 项目记忆/更新状态机/assemble --check 闸门）与另一条 v3.3 分叉线（自有 v3.5 loop → v3.6 双模式 → v3.7.0 插件中心，code 51）。v3.7.0 不是 Muse v3.5.0 的后代，覆盖升级会静默丢整批功能。v3.8.0 以 Muse v3.5.0 为基线，合入 v3.7 线的插件中心+双工作模式+AI 双向同步，版本号/code 均高于两线（3.8.0/52），两线用户都可覆盖升级到合并版（正式签名时）。
- 插件中心：按目标包分组、开关即时写、整组开关（搜索下作用于全组）、重启目标（强停/启动两段真实结果判定）、搜索/统计/编辑/删除/日志（probe_log 带时间标注，旧日志明示）；AI 三工具 lsposed_plugin_list/save/probe_log 与中心双向同步，save 五 action+校验+同名歧义拒绝。
- 双工作模式：改包/插件注入为任务级开关（持久化、启动快照、运行中切换只影响下一任务），与自动/协作/专家三模式正交。注入模式前端工具表过滤+执行前拦截，Java 桥层第二道拦截（callAsyncMode 透传任务模式，InjectGuard 拒改包类桥方法与 shell 写命令，比前端启发式更严）；shell 判定是启发式而非沙箱，手动 UI 操作不受注入拦截。
- 假状态修复：replace_text 桥 dispatch 接线（此前恒回未知方法）+回读校验才 verified；默认探针 saved 真值（lsposedPluginListEx，未落盘明示、不被动落盘）；prefs 同步失败回 PARTIAL 前缀明示旧配置复活风险；appAction forceStop 查 exit code；任务进度只计 done；信封 partial/unverified 不算 success；记忆空写/超限/疑似密钥拒绝；HookEntry 保留 Provider 文件优先双写新鲜度（未被 v3.7 线覆盖）。
- 未合入 v3.7 线的 loop.js（未接线死代码，含自死锁等 bug）；更新链路保持 v3.5 版（排除 CI-temp 包、下载不自动装、冷启动恢复），未回退 v3.7 线的更新回归。
- **未实现（明示）**：多 Agent、JADX/Apktool/baksmali 集成、Java 反编译、smali 编辑回编（dex/arsc 仍等长替换）、编辑器语法高亮。插件类型仍只有探针与方法日志，不能任意改返回值/逻辑。
- 验证：见 MERGE_NOTES.md 第二阶段记录（JS 全套+Java 测试+run_all+真编译验签）；插件中心/注入全流程真机未验。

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
- Agent 新增 `replace_text` 工具：按旧文本精确匹配后局部替换，默认要求唯一命中；可显式指定 expected_count，实际匹配数不一致则拒绝修改，避免错误替换或静默改错位置。
- Java 桥在同工作区锁内完成读取、匹配、快照捕获和原子写入；限制普通文件、拒绝符号链接、单文件 4MB、旧文本 1MB、替换文本 4MB。成功返回 `[状态: verified]` 与 SHA-256；失败明确返回 ERROR 且不写入。
- Agent 工具描述引导优先局部补丁、整文件覆盖仅用于确有需要；补丁操作纳入执行确认设置。修改当前打开文件时标记编辑器过期并刷新文件列表。
- 新增回归测试覆盖空匹配拒绝、有效补丁参数和 verified 结果。
- 重要边界：这是文本级精确补丁，不是 Java AST 重构，也不代表已集成 JADX/Apktool。JADX/Apktool、多 Dex/Split 反编译、Smali/Java 可视化编辑仍未落地；不宣称具备这些能力。
- 验证状态：本次执行前端 JS 回归测试与 assemble；Android Java 编译、APK 构建和真机测试需 JDK17/Android SDK 34 工具链及设备，未在当前环境完成。

## v3.2.0（versionCode 47：自主开发基础能力升级）
- 新增按工作区隔离的项目长期记忆：本机保存项目架构、重要文件、构建命令、已确认决策和未解决问题；AI 可通过 `project_memory_read` / `project_memory_write` 读取和更新，单项目最多 8000 字。
- 新增持久化任务计划：Agent 的 `todo_write` 不再只是临时显示，计划按工作区保存在本机；用户可手动勾选完成项，AI 更新计划时保留同名任务的完成状态。
- Agent 工作规范升级：多步任务先制定计划，执行中维护计划；开始时读取项目记忆，结束时写回新确认的项目事实；不确定信息标为待确认，不保存密钥/口令。
- 项目记忆和任务计划仅存当前设备 WebView 本地存储，不随工作区文件打包，也不自动同步到云端；清除应用数据可能导致其丢失。
- 验证：前端 JS 回归 100 项通过（含新增项目记忆隔离、任务计划持久化和 Agent 记忆工具集成测试）；完整 `run_all.sh` 仍需固定夹具 APK 和 Android 工具链才能完成构建/结构校验；未做真机验证。

## v3.1.3（versionCode 46：评审 1-6 修复）
- LSPosed 配置主通道改 XSharedPreferences：工坊保存插件时文件+SharedPreferences（MODE_WORLD_READABLE）双写，目标进程经 XSharedPreferences 读，不受 Android 11 包可见性限制（targetSdk>=30 应用查 ContentProvider 返回 null 导致插件不生效）；Provider 只读导出保留作兜底，两路读不到仍 fail-closed。xposedminversion 82→93。旧文件配置打开插件页时自动同步到 prefs（不把默认探针落盘）。
- 崩溃检测 epoch 正则容忍 logcat -v epoch 行首空格（`^\s*(\d+\.\d+)\s`，窗口判定加 MULTILINE），此前时间戳解析不到、崩溃段恒判旧段/窗口恒判不覆盖。
- root 组杀限定：未知哨兵只记 setsid 组长 pgid（pgid==子进程 pid），无 setsid 不记工坊应用组；killConfirmStatus 与 suGroupKillAndCheck 再加自身 pid/pgid 防御，绝不按组误杀同组无关进程。
- 更新：有新版但 Release 无 APK 附件时单独提示「没有安装包附件」，不谎报已是最新；downloadUpdate 移出 BRIDGE_MUTATING，900 秒下载期间保存文件等手工操作不再被锁（installUpdate 仍互斥）；installUpdate 异常关流+abandon 会话（openSession 失败按 sid abandon），不残留安装会话。
- 方法日志插件改 hookAllMethods 覆盖全部同名重载（含带参方法），无此方法明示 HOOK_FAIL。
- 未验证真机：XSharedPreferences 在目标进程实际读到配置（LSPosed 日志看 BRIDGE_OK/config missing）、崩溃检测真机 logcat、组杀、更新无附件/下载不锁/安装失败清理，须真机确认。

## v3.1.2（versionCode 45：个人版更新拦截）
- 个人版（包内带个人提示词 asset）发现 GitHub 新版仍亮红点、弹窗与状态文案提示有新版，但弹窗明确写清「这是个人版，GitHub 上是公开版，装了个人提示词会没，请等个人版包」，下载安装按钮禁用，不提供下载公开版的路径；手动检查同样。Java 侧只判断该 asset 是否存在、不读取内容，并对下载/安装再做一层拒绝（双保险）。公开版行为不变。
- 未验证真机：个人版真机弹窗文案与按钮禁用状态、公开版真机更新全流程，须真机确认。

## v3.1.1（versionCode 44：底栏/输入区错位修复）
- 底栏改五等分网格（minmax(0,1fr)+按钮 min-width:0），对话/应用/工具箱/终端/我的五项完整显示，不再只显示前两个。
- 输入区按钮缩小内边距、禁止换行，不再被撑成大圆；底栏与输入区改不透明底，聊天内容不再从下方透出。
- 未验证真机：须真机确认底栏五项、按钮尺寸与滚动时无穿透。

## v3.1.0（versionCode 43：MIUI 风 UI + GitHub 更新检测）
- UI 改 MIUI 风：浅色默认（已选深色的保留深色）、圆角卡片、柔和阴影、清爽配色（MIUI 橙主题色）、顶栏/底部导航/输入框毛玻璃（backdrop-filter）、悬浮胶囊底栏、更新弹窗圆角卡片。
- 更新检测：连接 GitHub sam36804/apk-ai-studio Releases API（releases/latest），启动每天自动静默检查一次 +「我的→软件更新」手动检查；有新版亮红点并弹窗显示版本/大小/更新说明。
- 一键下载安装：只许 GitHub https 地址（重定向逐跳校验域名），下载进度条，落盘前校验大小、包名、版本高于当前、签名证书与当前一致，不符删包拒绝；PackageInstaller 安装，无「安装未知应用」权限时先跳系统授权页，授权后回来再点安装。Manifest 新增 REQUEST_INSTALL_PACKAGES。
- 未验证真机：MIUI 风观感、毛玻璃在 WebView 的实际效果、GitHub 连通与下载、安装权限跳转与系统安装确认弹窗，须真机确认。

## v2.9.1（versionCode 41：合回 v2.8.5 三件套 + P1 数据丢失修复）
- 合回已真机验证的 v2.8.5（Markdown 版）三件套：AI 回复 Markdown 渲染（Agent/普通聊天/历史恢复统一，用户消息原文，先转义）、输入框/顶栏/底栏不透明+聊天滚动留白、加固厂商只引报告 packer/packerEvidence 原文不许凭 so 名猜。注：内部有两个同名 v2.8.5/code39——构建闸门版（本包基线）与 Markdown 版（已装机），v2.9.1 起合并为一线。
- P1 五项：崩溃恢复 bak 先恢复不先删（主目录不完整挪开保留）；强制重开整体替换前备份用户新增/修改文件到 .snapshots/.force-reopen-<ts> 并明示；/sdcard 大小写改名走临时名两段式、事后校验目标存在才报 OK；LSPosed 新建插件先成功读取现有配置才写回（读失败中止不覆盖）；在途任务重发先校验 AI 配置与工作区、受理成功后才清记录。
- LSPosed 语义修正：BRIDGE_OK 只在插件实际生效时打（注入行改 INJECTED）；配置读不到 fail-closed 不启用探针（禁用不复活，首次使用须在插件页保存一次）；目标包名留空=所有作用域；最后一个插件可删（空列表合法）；日志查看过滤 exit 标记、取尾部、旧日志假阳性提示；Hook 注册全程 try/catch、查配置 1500ms 超时不拖目标启动。
- P2：打包用户文件形态排除项降 unverified 明示；注解字符串与 const-string 共用放行（独占才禁）并降档明示；系统隐含权限真机解析豁免不再恒 failed；split ABI 精确匹配；dex 标识符扫描局部容错+上限；目录权限变化进回滚；chat DOM 上限保护 Agent 状态/暂停卡；editSaving 纳入手工互斥。
- **仍未修（明示）**：`.gitignore` 仍不在源码包内（整包覆盖同步会删仓库的，推送时注意保留）；verify_apk 仍不查 LSPosed 模块本身（xposed_init/HookEntry/元数据），模块坏构建仍可能假绿；工具链钉版放行口、Actions 浮动标签、工程路径含空格、钉死指纹未核对；断网重试不覆盖挂死/普通聊天/MCP、90 秒看门狗封顶、dex 指令内引用不查。Java 未真编译（无 JDK 静态自查+语法解析），未真机验证，workflow 未在 Actions 实跑。

## v2.9.0（versionCode 40：LSPosed 模块合一）
- 工坊本身即 LSPosed 模块：Manifest xposedmodule/description/minversion 82/scope 元数据（推荐作用域 tech.pingx.watchface，可再勾其它）、assets/xposed_init、HookEntry 入口。LSPosed 启用「APK AI 工坊」并勾目标作用域即可注入，不再需要 LSPilot。
- BRIDGE_OK 探针：注入先打 module injected，Application.attach 后经 PluginConfigProvider（导出只读 ContentProvider，目标进程无额外权限可读；不含密钥）读插件配置，有生效插件打 plugin loaded 并 Hook Activity.onCreate 打日志（包名/PID/Activity）。配置读不到按默认探针并在日志注明。全部 try/catch 不搞崩目标。
- 插件管理界面（工具箱→LSPosed 模块/插件）：新建/启用/禁用/删除探针与方法日志插件（无参方法）、目标包名（空=所有作用域）、看 BRIDGE_OK 日志。改后重启目标应用生效。
- Xposed API 82 为编译期桩（xposed-api/，签名与经典 API 一致），只进 javac classpath、构建断言桩类不进 dex，运行时由 LSPosed 提供真类。
- 未验证：真机注入（LSPosed 识别模块、作用域勾选、BRIDGE_OK 日志 PID）须真机确认；方法日志只支持无参方法。

## v2.8.5（versionCode 39：构建假绿修复，自我检查报告构建项）
- 签名闸门：`apksigner verify` 独立判错（旧写法失败不退出、坏包照常 BUILD_OK）；local/secret 签名后校验证书 SHA-256 指纹钉死值，secret 配错钥匙直接失败，不再静默产出不可覆盖升级的包。
- dex 入包逐项判错：d8 产物须恰好一个 classes.dex、zip 入包失败退出；签前/签后断言 classes.dex（魔数）/AndroidManifest/resources.arsc/assets/index.html（无残留占位符）、zipalign 对齐、包名与 versionCode/versionName；全部通过才落盘，失败不留坏包、不毁已有好包。
- 版本环境变量校验（防路径穿越/畸形版本）、同版产物已存在拒绝覆盖（重打须 `ALLOW_OVERWRITE=1`）、前端 `APP_VERSION` 与包版本不一致拒绝构建。
- assemble 校验占位符集合/源文件/残留占位符，原子写入；run_all 先拼前端再测、Java 工具链缺失 FAIL 不 SKIP、夹具固定为当版产物（或 `FIXTURE_APK` 指定），不再任意挑旧包。
- 工具链钉版校验：JDK 17 / build-tools 34.0.0 / android-34；CI 判定认 `CI=true` 或 `GITHUB_ACTIONS=true`，secret 只注入构建步骤；.gitignore 防钥匙/历史包/备份暂存集被 `git add .` 推上仓库。
- 本节只记构建层修复；Java/前端问题修复见各自记录，未真机验证、GitHub Actions 未实跑。

## 功能（v2.8.4：闸门竞态/哨兵复查/logcat 窗口/dex 深查）
- 停止闸门代次守卫：poll 在途手工放行后，迟到 CONFIRMED 不再覆盖「未确认全灭」明示；新闸门不被旧 poll 挡住轮询；终端页也加手工放行按钮。
- 未知哨兵存 pgid：killConfirmStatus 可按组复查清哨兵，不必干等 120 秒；同 call 多命令哨兵多值登记，后一条成功不清前一条未确认登记（只清同 pgid）。
- logcat 探活：-t 4000 窗口满且最早日志晚于启动时刻时降 partial（崩溃段可能已被刷出窗口），不报无崩溃 verified。
- dex validate 深查：annotations 目录/集合/条目、static_values encoded_array、code_item（insns/tries/handlers）全范围边界与索引检查；指令内引用仍不查。
- write_file diff：截断明示（每侧 100 行）；旧文件不可读（二进制/过大）明示 diff 不可比，不再整表冒充新增。diff 仍为事后掐头去尾记录，不是真 diff。
- 测试补覆盖：闸门竞态、diff 截断/不可比、断网重试（500 重试/400 不重试）、保活开关。JS 59/59、process_tree 1/1（桌面）。
- **仍未修（明示）**：断网重试不覆盖挂死型错误与普通聊天/MCP；非流式超时仍被 JS 看门狗约 90 秒封顶；dex 指令内引用不查。Java 未真编译（无 JDK 环境静态自查），未真机验证。

## 功能（v2.8.3：闸门误堵修复 + 宣称落差明示）
- 进程树未确认闸门：未知哨兵每次独立计时、二次确认成功精确清除本调用哨兵与标记，不再误堵 120 秒；su 组查只清同组残留，逃出进程组的后代保留登记不假确认；界面加「手工放行停止闸门」按钮，超时/手工放行 toast 明示未确认全灭。
- logcat 输出截断时探活降 partial（不报无崩溃 verified）；dex 工具描述改「结构/引用索引 validate（不查指令内引用与注解语义）」。
- **宣称落差三项未修（明示）**：① write_file diff 为事后记录、掐头去尾且截断未明示，不是真 diff；② 断网重试不覆盖挂死型错误与普通聊天/MCP；③ 非流式超时仍被 JS 看门狗约 90 秒封顶（Java 侧改长未生效）。排后续版本。
- 未真机验证：su 杀树、logcat 截断、闸门真机时序。

## 功能（v2.8.2：CI 签名不冒充 + 保存/MCP 小修）
- GitHub Actions 钉 ubuntu-24.04 + setup-java@v4（temurin 17，JAVA_HOME 用其输出）；构建/测试分步，测试失败仍上传 artifact（upload-artifact `if: always()`，无产物则报错）；sdkmanager 输出不再丢弃。
- CI 签名：无 `release.keystore` 时支持 Secrets 注入正式签名（见下「CI 签名」）；未配置则临时钥匙签名 + 大字警告 + 产物名标记 `CI-temp-signed-NOT-upgradeable`，不能覆盖升级正式版，绝不冒充。本地有 keystore 行为不变。
- 保存代次：`editSaving` 只由自己那一代保存回调清除，切文件（openFile）/切工作区都作废旧保存代次，旧回调不碰新编辑器、保存按钮不卡「保存中」。
- MCP 坏配置（缺 name/url、非 http(s)、类型错）过滤干净，不进列表与工具索引。
- 快照 begin 失败中止任务、不调模型、系统提示不宣称可回滚（已有，补测试）；Agent 运行中手工回滚/清理快照 JS 设防（已有，补测试）。
- 未真机验证：本版桌面 Node 测试 + 本地打包签名校验；CI 临时/secret 签名路径本地模拟验证，GitHub Actions 实跑未验。

## 功能（v2.8.1：小修复）
- 线程池中断标志清理、split 未合并验证提示、快照登记失败报错；tool_call id 去重、MCP 配置过滤坏项、解包/保存状态清理防卡死。

## 功能（v2.8.0：diff 显示/前端拆分/虚拟渲染/Actions）
- write_file 成功后显示可展开 diff（每侧最多100行，事后记录）；断网类错误自动重试；界面按钮加大、圆角统一（小调）。
- 前端源码拆到 app/web/（index.tpl.html/style.css/core.js/agent.js/chat.js），构建时 tools/assemble.py 拼回 app/assets/index.html；改前端改 app/web/，直接改 index.html 会被覆盖。
- 长聊天虚拟渲染只渲染可见部分；前台服务闪退修复；新增 GitHub Actions 自动编译（.github/workflows/build.yml）。
- 未做：Agent 流式输出、MainActivity 拆分、解包/搜索/打包提速、界面重做。真机待验：diff 显示、长聊天滚动、前台保活。

## 功能（v2.7.3：旧按钮/旋转/返回键/超时/前台保活/Split 安装）
- 聊天追加不重建旧按钮；旋转/深色不重建、返回键转后台、长任务前台服务保活；非流式超时 Java 侧可调，但 JS 看门狗仍约 90 秒封顶（v2.8.4 仍未修，旧文案「不再固定90秒」已更正）。
- Split 重签后 install-multiple、暂存 /data/local/tmp（base 用内置密钥重签覆盖自定义签名，签名不同需卸载重装数据清空；改 versionCode 的 split 拒绝）。
- 版本号快捷打包只响应明确指令；429/5xx 重试、截断提示、删重名死代码。真机重点：split 安装、前台保活与旋转。

## 功能（v2.7.2：Agent 不卡死 + 停止竞态 + 接线 + 验证层最小版）
> ⚠️ 真机门未过：本版只在桌面（Node 桩 + Java 桌面逻辑测试 + 打包签名校验）验证，未装真机、未连真实模型/MCP。真机全流程、停止压力、su 杀进程树、系统解析（getPackageArchiveInfo）等见交付清单，装机后需逐项实测，不要当真机已可用。

- 第0步 基线：备份 v2.7.1 源码并建可复跑测试（tests_v272），基线 8/8、step1 新验收基线仅 5/21（复现卡死）。
- 第1步 Agent 不卡死：畸形 tool_calls 逐个校验净化（无 function/缺 name/arguments 非法 JSON 或非对象等跳过不执行、ERROR 回模型；tool_calls 非数组回模型重发）；chain/loop/模型 HTTP/快照链抛错均 catch 收尾；stopAgent 无在途直接收尾、有在途等 Java 确认不假停止；MCP 拒绝/超时/工具表含 null 均有守卫回传。
- 第2步 停止竞态闭环：cancelCall 锁内复查（CallGate，取消与启动同一把锁决胜、不复活、回调只发一次）；active 快照 owner/代次/票据令牌，迟到 begin 不覆盖新 active；进程树未确认终止登记存活 pid 并设闸门（下一任务排队/终端拒绝，确认全灭才解除，未确认明示不写已终止）；Agent 运行中手工回滚/清理拦截；并发解包同工作区串行锁、快速切换取消旧解包。
- 第3步 接线最后一公里：Manifest warnings 全链路到达界面/Agent（文本「警告:」行 + JSON warnings 去重）；dex_search 命中带 [defined]/[referenced] 标注与计数；arsc/dex 未命中子串提示接线；splits 文件打开走 openWorkspaceSplits、报告渲染 splitsSource/manifestSplit、合并按钮可点、.merged 复核不假 OK（降 PARTIAL 并移除失效标记）；packVersion 独立 versionCode 输入（留空不改 code、不拼 code、倒退给可操作改法）；JS crashExtract 同步时间下限+包名精确 token；launch 未检出/旧 pid 降 PARTIAL；降级报告明示未分析；insertChat 暂停态顺序、保存代次防双存、解包失败恢复原工作区、captured.txt 损坏不误删快照。
- 第4步 验证层最小版（新增 Verify.java，纳入构建与上传集）：manifestEdit/arscReplace/dexReplace/pack/install/launch/snapshotBegin 失败返回结构化四档 `{status: verified|unverified|partial|failed, statusLabel, message, checks[], warnings[]}`，档位不靠文本前缀，旧格式无 status 一律不报已验证，UI 与 Agent 同显档位+验证项；改 Manifest 落盘前复读比对目标值 + 临时 zip 交系统 getPackageArchiveInfo 比对（系统无结果降 unverified，不冒充）；arsc 落盘复读整串计数比对；dex 替换完整 validate、落盘复读再校验、原无效不假 OK；打包产物验 Manifest 复读/系统解析/ApkVerifier 签名与证书指纹/zip 对齐（STORED .so 4096、resources.arsc 4 字节），不一致报 failed 且不设可安装路径；安装后自动启动探活（新 pid 存活≥3 秒+无新崩溃段才 verified）；快照 begin 失败中止任务、不调模型、不冒充可回滚。
- 明确不修（本版）：多 dex pending 内存占用、listDir 哈希成本、快照捕获成本、http 无重试/流式重定向处理、testAi 只看 2xx；dex 方法补丁/xref/字符串池重建排 v2.8（arsc/dex 仍仅等长替换）。
- 测试：tests_v272/run_all.sh 全跑（JS + 进程树模拟 + javac 7 个 Java + Java 桌面逻辑），结果见交付说明；桌面测试不等于真机验证。

## 功能（v2.7.1：v2.7 复核小修）
- 修快照阶段停止双 Agent、取消等 Java 确认、loadMore 双击写坏、特殊文件名回滚、splits 报告/.merged 假成功、图标删文件写坏 arsc、logcat 重连断流、多 dex 预检门控、证书指纹/arsc 总数接线、整串匹配明示、link 偏移、桥层类型校验、openProject 重新分析、用户删文件不恢复、packVersion 校验、上下文压缩 tool_calls；顺手 dex 标识符 force 入口（合法性仍校验）、versionCodeMajor 桥、hex 翻页/Agent hex、http 超时设置。
- 限制：arsc/dex 仅等长替换；split 不合并 arsc/dex 且 Manifest split 属性未清时报 PARTIAL；图标 vector/anydpi-only 如实报未换。

## 功能（v2.7：修假成功与丢数据（复核报告 P0/P1/P2））
- Agent 工具全部后台线程执行，界面可滚动/切换；Agent 可停止（取消 HTTP 与工具进程），单工具超时可调、超时回传已输出部分。
- Manifest 结构化编辑：versionName 任意长度、versionCode、应用名、权限增删、组件 exported；resources.arsc 字符串浏览/搜索/等长替换；Dex 字符串等长替换并修复 checksum/SHA-1；图标替换各密度。
- 打包安装闭环：install_apk/launch_app/force_stop 工具，打包卡片安装/安装并启动/分享，失败自动附 logcat 崩溃段；产物不覆盖、失败报阶段、支持自定义 keystore。
- 任务前增量快照、变更列表、逐文件/整任务回滚。
- Agent 带历史上下文、截断注明、read_file 分段；Dex 解析边界检查/MUTF-8/类方法上下文；split 清单与分目录解包、合并选项；报告证书 SHA-256/组件名单/权限分级/导出 Markdown。
- MCP tools/list 展示且 Agent 可调用；hex 查看/图片预览/文件排序与修改标记/正则搜索；终端多行与历史、logcat 实时；会话自动保存恢复、工作区改名/删除/占用、模型测试连接。

## 功能（v2.5：新图标）
- 图标换为深蓝紫渐变圆角底 + 白色 APK 文件卡 + 绿色安卓小标 + 青色代码尖括号；含五档 mipmap、圆形图标与自适应图标（前景 80% 缩放保 APK 字样在安全区）。

## 功能（v2.4：Agent 工具默认开启 + pack_apk 打包工具）

- Agent 工具模式默认开启（对话页开关可关，状态持久化）；系统提示明确 AI 运行在手机工坊内、可直接读写工作区/跑命令/打包，禁止只给脚本。
- 新增 Agent 工具 `pack_apk`（重打包+测试签名到工作区 `out/`，回报路径大小）与 `copy_file`/`move_file`/`delete_file`。

## 功能（v2.3：分享 APK 到工坊直接打开分析）
- 在文件管理器/微信等把 APK 分享到「APK AI 工坊」，或用工坊打开 .apk 文件，自动导入、建工作区、设为分析目标并回对话页；多个分享先打开第一个；非 APK 会拒绝并提示

## 功能（v2.2：对话页顶部可选分析应用）
- 对话页目标栏：选择/切换/清除分析应用，弹窗内可选已安装应用、已有工作区、文件管理器 APK 或路径，选中回对话页并显示应用名/包名，Agent 与普通聊天上下文默认针对该应用

## 功能（v2.1：Agent 默认直接执行，不弹窗确认；我的→Agent 执行可开回确认）

## 功能（v2.0 界面大改）
- 对话 Agent 首页：流式/思考折叠/停止插入排队/附件上下文/语音入口/Agent 工具模式
- 底部导航 对话/应用/工具箱/终端/我的，抽屉会话与最近工作区
- 工具箱：工作区文件、分析报告、Dex 搜索、日志、打包、插件模板、MCP 配置测试、性能、浏览器
- 实验页预留 LSPosed 注入/沙箱等架构级功能（未实现，已注明）

## 历史功能
- 系统文件管理器选 APK / 选已安装应用 / 输入路径，自动建工作区解包
- 文件树浏览、文本文件编辑保存
- 分析报告：包名、版本、权限、组件、签名、dex、native 库、框架与加固识别
- AI 聊天：带分析报告和当前文件上下文（自备 OpenAI 兼容接口，Key 只存本机）
- logcat 查看，一键发给 AI 分析
- 打包闭环：改版本号 → 重打包 → 测试签名 → 输出到 APK工坊/output/
- v0.7：root 逐路径实测 uid=0 并给出 Magisk 授权引导；打包流式压缩防大包内存溢出，
  resources.arsc 与 .so 不压缩并对齐（.so 页对齐）；找不到 versionName 时报错不写回；
  工作区跟随存储位置回退；源 APK 变化时提示确认后再重新解包
- v0.8–v1.0：分析报告加敏感权限/ABI/最大文件；加固与框架识别扩充（易盾/百度/阿里/
  娜迦/PairIP/DexGuard、React Native/Xamarin/Cocos）；编辑器查找/换行/字号/未保存提醒；
  AI 多轮上下文与失败提示；logcat 关键词与错误过滤、复制；打包前工作区预检与版本号校验；
  全局错误提示；搜索防抖与列表截断；浅色/深色主题；页内使用说明

## 安全边界（按当前默认行为如实写，个人 root 自用）
- 原包不覆盖，修改在工作区副本上进行。
- Agent 默认直接执行：run_command/write_file（含 root 命令）默认不弹窗确认，
  「执行前确认」开关在「我的→Agent 执行」，默认关、可开回。不是白名单模式，
  AI 给出的 shell 会被实际执行，只在自己可信的接口/提示词下使用。
- write_file/replace_text 落盘前展开真 diff 预览；「执行前确认」开启时预览后确认、拒绝不落盘，成败回写同一 diff 标签；旧文件不可读时明示不可比。
- API Key 存本机应用私有存储，不进源码仓库与发布包；Android 备份/换机迁移
  是否携带未真机验证，不要当已隔离。
- `app/assets/debug.p12` 是随包分发的测试签名钥匙（重打包测试签名用），
  不是正式签名钥匙；正式 `release.keystore` 绝不入库、绝不随包分发。
- `libs/apksig.jar` 是历史下载失败的 404 HTML，未被构建引用，构建时会警告；
  应删除该文件并 `git rm --cached libs/apksig.jar`（.gitignore 已加，
  但已跟踪文件不会自动取消跟踪）。

## 构建
工具链钉版：JDK 17、Android SDK build-tools 35.0.0、android-34 平台（BT34 的 d8 处理 libxposed-service 会 NPE，勿降版；本地无 BT35 走 GitHub Actions），
build.sh 逐项校验版本，不符直接失败。路径用环境变量指定
（`TOOLS` / `JAVA_HOME` / `BT` / `ANDROID_JAR`），或把工具链放工程内
`toolchain/`（jdk + android-sdk 布局）；都没设时借用别工程
`~/workspace/kaiadan_apk/tools` 并大字警告。
版本在 build.sh 顶部（当前 4.1.1 / versionCode 62；v4.0/code 60 为架构整理、随 v4.1.0/code 61 一并发布），界面
`app/web/core.js` 的 `APP_VERSION` 必须同步，不一致拒绝构建。
`VERSION_NAME`/`VERSION_CODE` 可用环境变量覆盖但会校验格式（防路径穿越）；
同版产物已存在时拒绝覆盖，重打同版显式 `ALLOW_OVERWRITE=1 bash build.sh`。
签后断言（verify/证书指纹/结构/对齐/包名版本）全部通过才落盘到 `output/`。
首次构建（本地无 keystore、非 CI）会自动生成 release.keystore
（请妥善保管，勿提交到仓库，已在 .gitignore）；新钥匙指纹与 build.sh
钉死值不同，须按构建输出把 `EXPECTED_CERT_SHA256` 改为新指纹，
否则下次构建被指纹闸门拦下（换正式钥匙后旧版不能覆盖升级）。
测试：`bash tests_v272/run_all.sh`（先拼前端；夹具固定为当版
`output/` 产物或 `FIXTURE_APK=<路径>`；Java 工具链缺失直接 FAIL，不 SKIP）。

## CI 签名（GitHub Actions）
仓库里没有、也绝不能提交 `release.keystore`。CI 构建（`.github/workflows/build.yml`）签名分三种：

1. **正式签名（可覆盖升级）**：在 GitHub 仓库 Settings → Secrets and variables → Actions 配置：
   - `RELEASE_KEYSTORE_B64`（必填）：正式 `release.keystore` 的 base64。本机生成：`base64 -w0 release.keystore`（macOS：`base64 -i release.keystore`），把输出整段粘进 secret，不要发到聊天/issue，不要提交仓库。
   - `RELEASE_KS_PASS`（必填）：keystore 密码。
   - `RELEASE_KEY_PASS`（可选）：key 密码，缺省同 `RELEASE_KS_PASS`。
   - `RELEASE_ALIAS`（可选）：key 别名，缺省 `apkstudio`。
   `build.sh` 把 B64 解码到临时文件（600 权限）签名、用完即删，解码后立即 unset B64、签后 unset 密码，密码走环境变量不进命令行；workflow 里 secret 只注入构建步骤。只配一部分（如有密码没 B64）构建直接失败，不静默降级。签后校验证书 SHA-256 指纹与 build.sh 钉死值逐字相等，secret 配错钥匙直接失败、产物不落盘。
2. **临时签名（未配置 Secrets 时）**：CI 环境（`CI=true` 或 `GITHUB_ACTIONS=true`）且无 secret 注入时生成一次性临时钥匙，日志大字警告 + `::warning::` + Step Summary 标注，产物名带 `CI-temp-signed-NOT-upgradeable`，不与钉死指纹比对。证书与正式版不同，**不能覆盖升级**已装正式版（卸载重装会清空数据），只用于验证构建或全新安装试用，不要当正式包分发。
3. **本地构建**：有 `release.keystore` 时正式签名且校验证书指纹钉死值；没有则首次生成新 keystore（新证书，与旧正式版不同则不能覆盖升级，须按构建输出更新钉死指纹）。

## 说明
测试签名与原版签名不同，安装重打包产物前需先卸载原版；
带签名校验的应用重打包后可能异常。

## v1.1
- 聊天流式回复（SSE）；接口返回 reasoning/thinking 时折叠展示思考过程，不返回时只显示发送/等待/已收字数/耗时状态，不伪造思考。
- 回复中可停止、插入新要求并继续（停当前后带新要求续答，保留已答部分进上下文）、或排队发送（完成后自动发，可取消排队）。
- 接口不支持流式时自动改非流式重试一次。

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
