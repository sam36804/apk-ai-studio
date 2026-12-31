# 当前架构（v5.4.0 盘点，基线 v5.3.4/code129）

## 形态
单 Activity + WebView 前端 + Java 桥 + 纯逻辑后端类。无 Gradle：
`build.sh` 手工 aapt2/javac/d8/zipalign/apksigner，工具链钉 JDK 17 /
build-tools 35.0.0 / android-34，minSdk 26、targetSdk 34。
前端 `app/web/{index.tpl.html,style.css,core.js,task.js,agent.js,chat.js,loop.js}`
由 `tools/assemble.py` 拼成 `app/assets/index.html`（构建前 --check 防分叉）。

## 组件（AndroidManifest.xml 实测）
| 组件 | 类型 | exported | 说明 |
|---|---|---|---|
| .MainActivity | Activity(singleTop) | true | LAUNCHER；SEND/SEND_MULTIPLE/VIEW 收 APK 分享打开 |
| .KeepAliveService | Service(dataSync) | false | 长任务保活前台服务+PARTIAL_WAKE_LOCK |
| io.github.libxposed.service.XposedProvider | Provider | true | LSPosed API 102 服务 |
| .PluginConfigProvider | Provider | true | 插件配置只读导出给注入进程（不含密钥） |
无 Receiver/Worker。LSPosed 入口 HookEntry（META-INF/xposed/java_init.list）。

## WebView Bridge
`AndroidBridge` 共 117 个 @JavascriptInterface 方法（MainActivity 内桥类），
覆盖：异步调用/取消(callAsync/cancelCall)、HTTP 流(httpPostStream/httpCancel)、
工作区文件(listDir/readFile/writeFile/replaceText)、分析(analyzeApk/dexSearch/
dexIndex/dexXref/methodDetail)、打包安装(packApk/installApk)、插件
(lsposedPlugin*)、录制(recorderGenerate)、抓包(capture*/captureBundle*)、
快照(snapshot*)、终端(runShell/runShellTimeout)、保活/飞行记录等。
导航拦截（v5.3.4 S1）：带桥 WebView 只放行 file:///android_asset/，
http/https 外链转系统浏览器，其余 scheme 拦截。

## 模块依赖（简化）
```
app/web (JS Agent/UI) --AndroidBridge--> MainActivity(编排/桥/锁/守卫)
  ├─ 分析: DexIndex/DexTools/UnifiedSearch/Arsc/Axml/JadxBackend/DexKitBackend
  ├─ 修改: SmaliEngine/Dexlib2Backend/DexRebuild/ProjectOps/Snapshot/SplitMerge
  ├─ 打包: Packer(debug测试签/自定义签)/InstallPlan/Verify/ZipGuard
  ├─ 抓包: CaptureBlock/BundleBlock(脱敏口径绑构建变体)
  ├─ 插件: PluginConfig/PluginConfigProvider/HookEntry/RecorderRuntime/RecordEngine
  ├─ 执行: Sandbox/ProcessManager(闸门)/InjectGuard
  └─ 基础: MemoryGuard/FlightRecorder/CrashLog/ToolSpecs/PermissionCoordinator(v5.4.0)
```
模块清单与体积见 module-inventory.csv；MainActivity 约 683KB/12529 行，
仍是最大风险点（见 known-risks.md），v5.4.0 只迁出 PermissionCoordinator。

## 入口面盘点（grep 实测）
- 进程启动：MainActivity 6 处、Sandbox 3 处（Runtime.exec/ProcessBuilder），
  其余类无直接 exec；root 命令经桥 runShell/runShellTimeout 与沙箱。
- 网络：MainActivity HttpURLConnection 多处（AI 接口/更新检查 GitHub/
  抓包通道/资料包上传），均设 connect/read 超时；其余后端类无网络。
- 反射/动态加载：HookEntry 5 处、PluginConfig 3 处（注入侧），主进程无
  DexClassLoader 加载外部 dex。
- 文件读写：工作区目录（应用专属+用户授权全盘）、快照、抓包文件、
  飞行记录；原子写=同目录临时文件+改名，取消删临时不落半截。

## 重型任务隔离现状
同进程（无独立进程）：heavyLock 公平串行锁（可中断取消）+ MemoryGuard
堆压守卫（≥85% 清 dex 缓存+GC，≥92% 建索引类明示拒绝不回退整份读 dex）
+ 有界线程池（core4/max8/queue64 AbortPolicy）+ CallGate 取消认领
（排队取消不复活、运行中标记）+ 沙箱超时杀进程树确认+清理残留明示。
jadx/DexKit 同进程，OOM/native 崩溃仍可能拖垮主进程——不假称隔离。

## 数据与隐私口径
个人版/公开版绑构建变体：个人版完整数据不脱敏、公开版抓包/资料包
打包前脱敏；个人提示词 asset 只进个人版（盲注入），公开版无此文件。
日志落盘前 FlightRecorder.redact 打码（v5.4.0 扩围 JSON/Cookie/URL）。
