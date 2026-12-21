# v3.8.0 合并第一阶段（前端）MERGE_NOTES

日期：2026-12-21。基线：Muse v3.5.0（本目录解压版，APP_VERSION 仍 3.5.0，本阶段未改版本/未改 Java/未打包）。
来源：v3.7.0（`~/workspace/analysis/apk-ai-studio-v370`）插件中心 + 双工作模式 + AI 双向同步。
复核报告：`~/workspace/your_files/apk-ai-studio-v3.7.0-复核报告.md`。个人自用口径，只看功能，不假 verified。

## 合入文件（只改前端源 + 生成产物 + 新增测试）

| 文件 | 改动 |
|---|---|
| `app/web/core.js` | 双工作模式（任务级开关、持久化、UI 渲染）、注入拦截纯逻辑（`modeToolBlockReason`/`injectShellBlockReason`/`filterToolsForMode`/`workModeSystemPrompt`）、`memorySecretLike`、`projectMemoryWritePlan`；插件页标题改「插件中心」，切到插件页自动刷新列表 |
| `app/web/chat.js` | 插件中心全量（分组/开关/整组开关/重启目标/搜索/统计/编辑/删除/日志）、AI 同步后端（`validatePluginCfg`/`lsposedAiList`/`lsposedAiSave`）、`lsposed_plugin_list/save/probe_log` 三工具注册（类别/只读/确认名单）、`agentToolsAll(run)` 按任务模式过滤、`runToolAsync` 执行前拦截、记忆写入走计划函数、`parseResult` 识别 `[状态: verified/unverified/partial/failed]` 前缀 |
| `app/web/agent.js` | `sendAgent` 启动快照 `run.workMode`（任务级锁定）、系统提示拼入三模式规则 `modeRule`（原 v3.5 定义了却没拼入，一并修复）+ 工作模式提示、工具表 `agentToolsAll(run)`、待恢复任务持久化 `workMode`、状态行显示模式 |
| `app/web/task.js` | 调度器 `summary().progress` 只计真 done（见下） |
| `app/web/index.tpl.html` | 对话页改包/注入双按钮卡 + 注入快捷入口；工具箱「插件中心」入口；插件页改为插件中心（统计/搜索/分组列表 + 强停重启目标 + 新建/编辑表单），保留旧插件模板卡 |
| `app/web/style.css` | v3.7 插件中心分组/开关样式（追加，未动 v3.5 更新样式） |
| `app/assets/index.html` | `python3 tools/assemble.py` 生成产物（421,738 字节，APP_VERSION=3.5.0） |
| `tests_v272/merge_v380_test.js` | 新增合并功能 JS 测试（249 项，见下） |
| `MERGE_NOTES.md` | 本文件 |

未改：全部 Java、`build.sh`、版本号、`tools/assemble.py`（mode 逻辑并入 `core.js`，不新增 web 源文件，故 EXPECTED 占位符集合不变，`--check` 闸门原样保留）。

## 取舍

- **保留 v3.5**：任务中心（`page-task`/`task_plan`/`task_step`）、`.ai/` 项目记忆、DexIndex/xref 工具、真 Diff（LCS）、Markdown 渲染、更新状态机（`checkUpdate/updateDot/updateBox/downloadUpdate/installUpdate` 标记）、assemble `--check` 闸门、自动/协作/专家三模式。测试中有保留项标记断言。
- **合入 v3.7**：插件中心 UI（分组/开关即时写/整组开关/重启目标/徽标/编辑删除日志/统计/搜索）、AI 双向同步（list 分组报开/关数、save 后刷新中心、提示词明示）、双模式与插件三工具、记忆 append + 疑似密钥拒绝。
- **双模式调和**：三模式（自主程度）与改包/注入（任务路线）正交。改包/注入做成**任务级开关**：选择持久化（`apkstudio_work_mode`），`sendAgent` 时快照进 `run.workMode`；运行中切换只影响下一个任务并 toast 明示，不中途解锁当前任务拦截（修报告 P2「模式切换不绑定任务」）。UI 双按钮 + 说明 + 注入快捷入口始终可见。
- **不合入**：`loop.js`（死代码，含自死锁等 bug）、多 Agent 冒充、v3.7 的更新链路回归、v3.7 `HookEntry` 删 Provider 文件优先逻辑（v3.5 基线 Java 本来就有，Java 阶段勿覆盖）、v3.7 样式对更新卡片样式的删除。

## 注入模式拦截（修 P0-3）

执行前双层拦截，拦截一律明示原因回模型，不静默：

1. **工具表过滤**：注入任务不向模型暴露改包/MCP 工具。
2. **执行前判定** `modeToolBlockReason(name,args,run.workMode,wsPath)`（模型幻觉调用也拦）：
   - 改包/写文件工具：`write_file/replace_text/copy_file/move_file/delete_file/pack_apk/install_apk/manifest_edit/dex_replace_string/arsc_replace_string/merge_splits`，另加写工作区的 `screenshot/test_script/ai_memory_rebuild`；
   - MCP 工具（能力未知）全拦；
   - `run_command` 逐命令判定 `injectShellBlockReason`：`pm/cmd package install|uninstall|clear|enable|disable|grant|revoke`、`rm/mv/cp/rsync/install/ln/shred` 触及工作区/APK 或写非临时路径（`cp` 读工作区写 `/tmp`、`/data/local/tmp` 放行）、重定向写文件（`>/dev/null`、`2>/dev/null`、引号内 `>` 放行）、`sed/perl/ruby -i`、`dd of=`、`tee`、`truncate`、`unzip` 非只读、`zip/jar/apksigner/zipalign/apktool/baksmali/smali/d8/dx`、`aapt` 非 dump/list、`curl -o/-O`、`wget` 写文件、解释器内联脚本含写/执行操作、`mkdir/touch/chmod/chown` 非临时目录、`settings put/setprop/mount/reboot/svc`；`su/sh/bash -c '...'` 内层递归查，`sudo/busybox/toybox/xargs` 前缀穿透，分号/`&&`/`||`/管道逐段查，工作区路径上不在只读名单的命令也拦。
   - 放行：只读分析（`dex_search/dex_index/dex_xref/analyze/manifest_info/read_file/search_workspace` 等）、日志、插件三工具、`launch_app/force_stop`（重启目标）、计划/记忆、`cat/grep/logcat/am force-stop/pm list|path/dumpsys/md5sum/unzip -l/aapt dump` 等只读命令。
   - 说明：shell 判定是启发式而非沙箱（个人自用口径），提示词已明示不要绕过；真沙箱需 Java 阶段在 `runShellTimeout` 侧加模式参数，见桥清单。

## 前端侧 P1 修复对照（报告编号）

- **#4 任务状态造假**：v3.5 任务中心进度本就只计 done；补 `task.js` 调度器 `summary().progress` 改为 `done/total`（原 `done+skipped+cancelled`，失败/取消/跳过会凑出 100%），`finished/allDone` 仍分开。Agent 收尾状态行本就区分停止/中止/截断/完成，未动。
- **#5 信封 success**：`toolEnvelope`/`TaskEngine.makeEnvelope` 本就只有 verified 才 success；但 `parseResult` 不认 `[状态: partial]` 文本前缀（会降成 unverified，verified 也被降），已补识别，partial/unverified 信封 success=false 有测试。
- **#6 记忆空写**：`projectMemoryWritePlan` 纯函数统一判定——空写、无工作区、疑似密钥、append/replace 超 8000 字一律拒绝明示（append 不截新内容、replace 不静默截断）；工具描述/schema 加 `mode=append|replace`。
- **#7 prefs 同步失败被吞/旧配置复活**：`lpSaveVerdict` 判定 `OK+同步失败警告` 与 `PARTIAL` 前缀均为 partial 不算成功；UI toast + `lpResult` 明示「目标进程可能读旧配置（已禁用插件可能复活），请重试保存」，保存后按文件真值刷新列表；AI save 返回 `[状态: partial]` 明示不得宣称生效。HookEntry 文件优先逻辑在 v3.5 Java 已有（见桥清单，勿回退）。
- **#8 默认探针假状态/被动落盘**：列表仅有默认探针（`bridge_ok_probe` 全作用域）时统计行 + 行徽标 + AI list 明示「默认展示·可能未落盘、未生效（桥暂不能与已保存同名探针区分）」；UI 新建时 confirm 明示且不带默认探针落盘，AI create 自动不带入并在结果中明示。根治需 Java 桥区分，见桥清单。
- **#9 重启目标恒成功**：`restartResultVerdict` 按强停/启动两段真实返回判定，ERROR/PARTIAL/非零 `[exit=]`/无返回都明示失败环节，不恒报「已重启」；`lpResult` 显示两段原始返回。Java `appAction forceStop` 不查 exit code，见桥清单。
- **#10 probe_log 无时间标注**：`probeLogAnnotate` 解析最新一条时间（`MM-DD HH:MM:SS` 与完整日期，含跨年修正），标注约几分钟前；>10 分钟明示可能是旧日志；无时间戳明示无法判断新旧；未来时间明示时钟不一致。UI 日志与 AI `lsposed_probe_log` 共用。
- **#11 搜索下整组开关只作用子集**：分组/整组开关始终基于全量列表按 target 作用于全组（`pluginGroupTogglePlan` 纯函数），搜索只过滤显示行；组头明示「搜索命中 x/y，整组开关作用于全组 N 个」，按钮标注「全部打开（全组）」。
- **#12 工作区改名/删除记忆键**：v3.5 前端已有 `migrateProjectStore`/`clearProjectStore` 且改名/删除路径已接线，本阶段补测试覆盖四类键（`project_memory/task_plan/task_plan_v35/build_history_note`）迁移+清旧键+删除清键。
- 附带：AI save 同名多插件按名定位歧义拒绝并提示用 id；id 与 name 指向不同插件拒绝；UI 新建同名 confirm；桥缺失时插件中心/AI 工具诚实降级明示，不假装已加载/已保存。

## Java 桥方法清单（下一阶段合入/核对）

前端插件中心依赖的桥方法在 v3.5 基线 Java 中**已存在**（与 v3.7 同名同签名），本阶段前端可直接工作；缺失/需修的是下面标注项。来源文件均为 `app/src/com/lvmancang/apkaistudio/MainActivity.java`（除注明外）。

| 方法 | 参数 | 返回 | 现状（v3.5 基线） | Java 阶段要做 |
|---|---|---|---|---|
| `B.lsposedPluginList()`（同步 @JavascriptInterface） | 无 | 插件配置文本（一行一个，tab 分隔转义）；无配置时回默认探针文本；失败 `ERROR: ...` | 已有 | **需加区分**：新增 `lsposedPluginListEx()` 回 JSON `{"saved":bool,"text":"..."}`（或等价标记），让前端能区分「未落盘默认探针」与「已保存配置」；前端现为启发式明示。`PluginConfigProvider.readConfig` 无文件回 `PluginConfig.defaultText()` 是根源 |
| `B.lsposedPluginSave(text)`（同步） | 配置文本 | `OK 已保存 N 个插件...`，prefs 同步失败时 OK 后缀警告；失败 `ERROR: ...` | 已有（文件 + SharedPreferences 双写，`syncPluginPrefs`） | 建议 prefs 同步失败改回 `PARTIAL ...` 前缀（前端已兼容两种）；保持文件先写、prefs 后同步的顺序 |
| `bridgeCall('appAction', ['forceStop', pkg, ''])` | action/pkg/path | `OK am force-stop <pkg>` / `PARTIAL ...` / `ERROR: ...` | dispatch 已有；但 `appAction` 对 forceStop **不查 `CmdResult` exit code**，命令失败也回 OK | forceStop 检查 exit code，非零回 `ERROR:`（clearData 已查 Success，可参照）；前端已按返回判定，但 Java 不查码时前端无从知道真失败 |
| `bridgeCall('appAction', ['launch', pkg, ''])` | 同上 | `launchApp(pkg)` 结果文本 | 已有 | 核对 launch 失败是否明示 ERROR/PARTIAL（前端按 ERROR/PARTIAL/`[exit=]` 判定） |
| `bridgeCall('runShellTimeout', [cmd, root, sec])` | 命令/root/超时秒 | stdout+stderr+`[exit=N]` | 已有（插件日志、AI probe_log 用） | 可选加固：注入模式真沙箱需在此加模式参数并在 Java 侧拒绝写命令（前端启发式拦截之外） |
| `bridgeCall('replaceText', [path, expectedOld, replacement, expectedCount])` | 路径/旧文本/新文本/期望命中数 | `[状态: verified] ...` 或 `ERROR: ...` | **dispatch 缺分支**（报告 P0-2，v3.5/v3.7 同缺）：`replaceText` 的 @JavascriptInterface 方法存在，但 `dispatch()` 无 `"replaceText"` 分支，恒回「未知异步方法」 | **必修**：dispatch 加 `if ("replaceText".equals(m)) return replaceText(a.optString(0), a.optString(1), a.optString(2), a.optInt(3, 1));` |
| HookEntry 读配置（非桥，目标进程侧） | — | — | v3.5 `HookEntry.java` 已有 Provider 文件优先于 XSharedPreferences（防 prefs 同步失败时旧配置/已禁用探针复活）+ method_log 配置不全打 `HOOK_FAIL`；**v3.7 两处都删了** | **勿用 v3.7 HookEntry 覆盖**，保留 v3.5 版 |

前端对缺失桥的降级：`lsposedPluginList/lsposedPluginSave` 不存在时，插件中心统计区/列表与 AI 工具都明示「桥不可用…未假装已加载/已保存」并返回失败，不假成功（有测试）。

## 测试结果（实跑）

```bash
python3 tools/assemble.py          # ASSEMBLE_OK 421738 bytes APP_VERSION=3.5.0
python3 tools/assemble.py --check  # ASSEMBLE_CHECK_OK
node tests_v272/merge_v380_test.js        # 新增：249 pass / 0 fail
node tests_v272/run_tests.js app/assets/index.html  # 既有：104 pass / 0 fail（无回归）
node tests_v272/task_engine_test.js       # 既有：158 passed / 0 failed
node tests_v272/process_tree_test.js      # 既有：1 pass / 0 fail
```

新增测试覆盖：注入工具拦截名单/改包放行、run_command 旁路 28 例拦截 + 17 例只读放行、工具表过滤、任务级锁定（运行中切换不解锁，含 Agent 全流程两轮模型请求真跑）、模式持久化/UI、插件分组/统计/搜索下整组开关全组、默认探针明示与不被动落盘、prefs 同步失败 partial（UI+AI+信封）、AI save 五 action/校验/同名歧义/UI 同步刷新、桥缺失降级、重启结果判定、probe_log 时间标注（新/旧/无时间/未来）、任务进度只计 done、信封四档、记忆空写/超限/append/密钥、工作区改名迁移/删除清键、保留项与 loop.js 未合入标记。

未跑：`run_all.sh` 全套（需夹具 APK + Java 编译，本阶段不打包/不改 Java）；真机未验。

## 遗留问题

1. Java 桥清单四项待下一阶段：`replaceText` dispatch（P0）、默认探针 saved 标记、`appAction forceStop` 查 exit code、prefs 失败改 PARTIAL 前缀（可选）；HookEntry 勿回退 v3.7。
2. 注入 shell 拦截为前端启发式，非沙箱：复杂 shell 构造（变量拼接命令名、base64 解码执行等）可能绕过；真拦截需 Java 侧模式参数。手动 UI（打包按钮/终端页）不受注入模式拦截，是用户主动操作，未做限制。
3. 默认探针判定为启发式：用户真保存了仅一个同 id 全作用域探针时会被标「可能未落盘」，新建时 confirm 后不带入——桥加 saved 标记后应改走真值。
4. 插件中心/注入全流程未真机验证：开关/分组/搜索布局、重启目标生效、BRIDGE_OK 新日志、LSPosed 作用域勾选后的实际注入。
5. 版本号仍 3.5.0（本阶段不改版本）；发布 v3.8.0 时需同步 `APP_VERSION` 与 build.sh 并走正式签名，勿覆盖升级出分叉。

---

# v3.8.0 合并第二阶段（Java 合入与修复）

日期：2026-12-21。版本已升 **3.8.0 / versionCode 52**（build.sh + `app/web/core.js` APP_VERSION 同步；Manifest 无硬编码版本，aapt2 注入）。README/ITERATIONS 已加 v3.8.0 条目并厘清分叉史（v3.5 线 code50 与 v3.7 线 code51 合并为 v3.8.0/code52，未实现明示多 Agent/JADX/Apktool/baksmali/smali 回编）。

## Java 改动清单

| 文件 | 改动 |
|---|---|
| `MainActivity.java` dispatch | **replaceText 分支必修**：`dispatch` 加 `"replaceText"` 分支（工具注册→dispatch→实现→`[状态: verified]`+SHA-256 全链验证，run_tests v330 + 真编译）；dispatch 签名加 workMode/ws，执行前过 InjectGuard |
| `MainActivity.java` replaceText | 合入 v3.7 线直接读字节修（正文以 `ERROR:` 开头不误拒、二进制拒绝）；写入后回读逐字比对才报 verified，不一致报 partial |
| `MainActivity.java` callAsyncMode | 新增 `@JavascriptInterface callAsyncMode(id,method,argsJson,kind,workMode,ws)`；旧 callAsync 三/四参保留（空模式=手动 UI，不受注入拦截） |
| `InjectGuard.java`（新增，纯逻辑） | 注入模式 Java 侧真拦截：改包/写文件桥方法全拦（writeFile/replaceText/fileOp/pack*/installApk/manifestEdit/dexReplace*/arscReplace/replaceIcon/mergeSplits/screenshot/testScript/aiMemoryRebuild/snapshotRollback/Clean/openWorkspace*/reopen*/downloadUpdate/installUpdate）；appAction 只放行 forceStop/launch；runShell/runShellTimeout 逐命令判定（与前端一致或更严：命令替换/反引号递归、find -delete/-exec、管道喂解释器、解释器跑脚本文件、变量命令名、sudo -u root 前缀穿透、xargs 无显式目标、content 写、pm suspend/hide、tar/7z、解释器内联整串查分号漏检）。快照 begin/end/list/changes 放行（系统保护，注入任务也要建快照）；回滚/清理拦截。**启发式非沙箱**，MCP 工具不经 Java 桥、仍靠前端拦截 |
| `MainActivity.java` appAction | forceStop/clearData 查 `CmdResult.exit`，非零回 `ERROR: ... [exit=N]`（此前命令失败也回 OK）；launch 本就走 Verify.failed 明示，未改 |
| `MainActivity.java` lsposedPluginSave | prefs 同步失败改回 **`PARTIAL ...` 前缀**明示文件已写、目标可能读旧配置/已禁用插件复活（前端 lpSaveVerdict 兼容，UI+AI 均判 partial 不算成功）；文件先写、prefs 后同步顺序不变 |
| `MainActivity.java` lsposedPluginListEx（新增） | 回 JSON `{"saved":bool,"text":"..."}`：saved=false=从未保存、text 为默认探针展示未落盘；saved=true=已落盘（含用户真保存的同 id 探针，不误标）；文件损坏/过大回 ERROR 不冒充。旧 lsposedPluginList 保留兼容 |
| `PluginConfigProvider.java` | 新增 `hasSavedConfig()`（文件存在即已保存，空列表也算） |
| `HookEntry.java` | **未动**：保留 v3.5 Provider 文件优先于 XSharedPreferences 双写新鲜度 + method_log 配置不全 HOOK_FAIL，未被 v3.7 版覆盖（diff 核对） |
| lsposed 三工具 Java 缺口 | list/save/probe_log 依赖的 lsposedPluginList/Save、appAction、runShellTimeout(logcat) 均已存在且与前端对齐；本阶段补齐 saved 标记、PARTIAL、forceStop exit 三处缺口，无新增重复 Hook 工具 |

## 前端桥对齐（最小改动，已 assemble --check）

- `chat.js` bridgeCall：Agent 任务经 `callAsyncMode` 透传 `run.workMode`+工作区路径给 Java（旧桥无此方法回退 callAsync）；手动 UI 传空模式。`BRIDGE_MUTATING` 补 `replaceText`。
- `chat.js` 插件读配置统一走 `lpReadConfig()`：优先 lsposedPluginListEx saved 真值（统计行/行徽标/AI list 明示「Java 已确认未落盘」；saved=true 同 id 探针不误标、AI 新建保留；saved=false 新建不带默认探针），旧桥 saved=null 退回启发式；Ex 返回 ERROR 时 UI/AI 明示失败不假装为空、AI save 中止不覆盖。
- `core.js` APP_VERSION=3.8.0；注入系统提示明示前端+Java 双重拦截、shell 启发式非沙箱。
- `app/assets/index.html` 重新 assemble：423,812 字节，APP_VERSION=3.8.0，`--check` 通过。

## P1 Java 相关逐项核对（v3.7 复核报告编号）

- #7 prefs 同步：PARTIAL 前缀 + 前端 partial 判定 + HookEntry 文件优先保留，假成功链闭环。
- #8 默认探针：saved 真值区分，未落盘明示且不被动落盘，真保存同 id 不误标。
- #9 重启目标：forceStop 查 exit、launch Verify.failed、前端两段判定，不恒报已重启。
- #10 probe_log 时间：前端时间标注保留（Java logcat 原始行带时间戳），旧日志明示。
- #12 工作区改名/删除记忆键：Java renameProject 同步 activeSnap.renameWs、deleteProject 成功 clearIfWs；前端 migrateProjectStore/clearProjectStore 已接线（第一阶段测试覆盖）。删除 PARTIAL 时前端清记忆键、Java 不清 active（目录可能残留，不串项目）。
- #13 更新链路：保持 v3.5 版未回退（CI-temp 排除、下载不自动装、冷启动恢复、Java checkUpdate 403/429 限流明示均在）。

## 测试与编译（实跑，工具链 ~/workspace/tools JDK17+SDK34）

```bash
python3 tools/assemble.py            # ASSEMBLE_OK 423812 bytes APP_VERSION=3.8.0
python3 tools/assemble.py --check    # ASSEMBLE_CHECK_OK
node tests_v272/merge_v380_test.js   # 271 pass / 0 fail（249 + 新增 saved 真值/PARTIAL/callAsyncMode 透传 22 项）
node tests_v272/run_tests.js app/assets/index.html  # 104 pass / 0 fail
node tests_v272/task_engine_test.js  # 158 passed / 0 failed
node tests_v272/process_tree_test.js # 1 pass / 0 fail
# Java 桌面测试（run_all 内）：Step2 12 / Step3 7 / Step4 17 / Lsposed 7 /
#   InjectGuard 166（新增）/ DexIndex 11 / ProjectOps 14，全过
bash tests_v272/run_all.sh           # RUN_ALL_OK（已把 merge_v380 + InjectGuardTest 接入 run_all）
TOOLS=~/workspace/tools bash build.sh # BUILD_OK 3.8.0/52，VERIFY_OK（包名/版本/结构/对齐/签名断言全过）
```

- APK：`build-out/APK_AI工坊_v3.8.0.apk`（与 `output/` 同一份，1,267,755 字节）
  SHA-256 `1dd4b0904ab871a8aa1b6cf38d17d773e7672855d692dd44012684c998508c97`
- 独立验签：apksigner verify Verifies，v2/v3 true，1 signer；aapt2 badging `com.lvmancang.apkaistudio versionCode=52 versionName=3.8.0`。
- 签名：本机新生成 local-new 钥匙（`release.keystore`，已 gitignore，证书 SHA-256 `48434bc0…ffaab`），**不能覆盖升级正式版**，卸载重装丢数据；正式发布走仓库 secret 正式签名。注意：下次本地 build.sh 会以 local 模式用这把钥匙并被证书指纹闸门拦下（指纹≠钉死值），重打需 `ALLOW_UNPINNED_CERT=1`（仅本地演练）或换正式钥匙。
- 未覆盖 your_files 交付物，下一阶段统一交付。

## 遗留问题（第二阶段后）

1. 真机未验：插件中心/注入全流程（开关/分组/搜索布局、重启目标生效、BRIDGE_OK 新日志、LSPosed 作用域勾选后实际注入）、callAsyncMode 在真机 WebView 的反射调用、lsposedPluginListEx 真机返回、注入 Java 拦截真机表现、更新全流程。
2. 注入 shell 拦截仍为启发式（前端+Java 双层），非沙箱：变量拼接/编码解码执行等复杂构造可能绕过；MCP 工具只靠前端拦截；手动 UI（打包按钮/终端页）不受注入模式限制（用户主动操作）。
3. 同步桥方法（lsposedPluginSave/makePlugin/renameProject 等）不经 dispatch 模式判定，靠前端工具层拦截，模型无直接调用路径。
4. 本地新钥匙签名不能覆盖升级正式版（见上）；正式发布须走 Actions secret 签名并确认指纹钉死值。
5. 未实现：多 Agent、JADX/Apktool/baksmali、Java 反编译、smali 回编、语法高亮；dex/arsc 等长替换、split 合并限制等既有边界不变。
