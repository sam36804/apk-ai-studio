# 权限与隐私审计（v5.4.0，AndroidManifest.xml + 代码实测）

## 权限逐项
| 权限 | 用途（代码证据） | 必要性 | 结论 |
|---|---|---|---|
| INTERNET | AI 接口/更新检查/抓包通道/资料包上传(HttpURLConnection) | 核心 | 保留 |
| REQUEST_INSTALL_PACKAGES | 非 root Session 安装兜底(canRequestPackageInstalls 检查后跳授权页) | 改包闭环 | 保留，用户授权后才用 |
| QUERY_ALL_PACKAGES | listApps 枚举已装应用选分析/插件目标 | 核心 | 保留（queries intent 不够：需全量列表） |
| MANAGE_EXTERNAL_STORAGE | 读写用户指定 APK/工作区(requestAllFiles 跳系统授权页) | 核心 | 保留；SAF 无法覆盖任意路径工作区/root 场景 |
| READ_EXTERNAL_STORAGE(maxSdk32) | 旧系统读外部存储 | 兼容 | 保留，33+ 不申请 |
| FOREGROUND_SERVICE(+DATA_SYNC) | KeepAliveService 长任务保活 | 长任务防回收 | 保留 |
| WAKE_LOCK | 保活 PARTIAL_WAKE_LOCK | 同上 | 保留 |
| POST_NOTIFICATIONS | 前台服务通知可见(API33+ 运行时，只问一次) | 保活可见性 | 保留，PermissionCoordinator 判定 |
| REQUEST_IGNORE_BATTERY_OPTIMIZATIONS | 电池豁免只问一次 | 后台冻结防护 | 保留 |

无相机/录音/定位/通讯录/短信等无关权限。root 能力不走权限声明，
经 su 命令（用户设备 root 授权），注入模式另有 InjectGuard 拦截。

## 明文 HTTP 使用点清单
- Manifest usesCleartextTraffic=true（全局放行，原因：用户自配局域网
  AI/抓包服务器常为 http；无硬编码明文生产端点）。
- 代码内 http:// 字面量仅 scheme 白名单判定（MainActivity 外链放行、
  CaptureBlock 服务器地址校验：无 scheme 默认补 https://，http 须用户显式填）。
- 更新检查走 https://api.github.com（硬编码 https）。
- AI 接口/抓包通道/资料包服务器地址由用户配置，界面明示目标；
  上传前预览+回下载核哈希（BundleBlock），未授权不上传。

## debug.p12 隔离
app/assets/debug.p12 是随包公开测试钥匙，仅 Packer.signWithResult
给重打包产物做测试签名。工坊自身正式签名走 release.keystore/
CI secret，证书指纹钉死 b8967ac6…，签后逐字校验。
v5.4.0 build.sh 新增闸门：签名钥匙路径指向 debug.p12/assets 或
apksigner sign 行引用 debug 即拒绝构建；探针 V540GovernanceTest 断言。

## 敏感字段脱敏
- 飞行记录/诊断导出：FlightRecorder.redact 落盘前打码，v5.4.0 扩围
  JSON 引号键（含嵌套）、Cookie/Set-Cookie 整值、x-sign/x-sid/session、
  URL 参数（access/refresh token 等）、Bearer、sk-/ghp- 类、URL userinfo。
- 公开版资料包：BundleBlock.scrubPublicText 另打码邮箱/手机号/JWT/
  私人域名/内网 IP；个人版按用户口径完整不脱敏（构建变体锁定，
  页面/桥参数不可切换）。
- 单测：V540GovernanceTest 脱敏项覆盖大小写/嵌套 JSON/Header/URL。

## 未做/残余
- 未收紧 cleartext 到域名白名单（用户服务器地址不定）；未改 Provider
  exported；真机权限弹窗/授权回收行为未验。
