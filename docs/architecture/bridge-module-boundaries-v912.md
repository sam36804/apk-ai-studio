# Bridge 模块边界（v9.1.2 阶段6 小步治理）

结论：本阶段只做梳理与边界冻结，不大重写、不改 JS Bridge 行为。
继承链与方法面以 `releases/9.1.2/bridge_api_manifest.json`（139 签名/
138 唯一名）为权威清单，阶段1 反射测试零差异；本文行数/注解数为
2027-01-02 源码实测（注解 grep 含 BridgeCore 等层的抽象声明，
不等于 JS 可见方法数）。

## 继承链（单链，Bridge 为唯一入口类）

```
BridgeCore
 └ BridgeMcpHttp └ BridgeDevice └ BridgeWorkspaceOpen
    └ BridgeWorkspaceFiles └ BridgePack └ BridgeSearchFiles
       └ BridgePlugin └ BridgeCapture └ BridgeBundle
          └ BridgeShellSandbox └ BridgeManifestDexEdit
             └ BridgeInstall └ BridgeSnapshot └ BridgeDexTools
                └ BridgeAnalysis └ BridgeMiscUpdate └ Bridge
```

`BridgeDispatch`（已知方法登记/分发前拦截）与
`BridgeResultController`（结果回传）是独立 final 类，不在继承链上，
是已落地的组合式拆分样例；后续迁移照此模式，不新增继承层。

## 各层职责（只许做本层的事）

| 层 | 行数 | 职责 | 不许 |
|---|---:|---|---|
| BridgeCore | 1223 | 宿主引用、异步调用/取消闸门、dispatch 入口、共享锁与状态 | 具体业务实现 |
| BridgeMcpHttp | 478 | MCP/HTTP 中转轮询与信封 | 抓包/分析业务 |
| BridgeDevice | 387 | 设备/应用信息、进程与命令入口 | 工作区文件语义 |
| BridgeWorkspaceOpen | 1041 | 工作区打开/导入/选择 | 打包签名 |
| BridgeWorkspaceFiles | 738 | 工作区文件读写（经事务/备份服务） | 直接裸写绕过 FileTransaction/FileBackupStore |
| BridgePack | 555 | 打包入口编排（委托 Packer/Verify） | 自行实现签名 |
| BridgeSearchFiles | 519 | 文件/文本搜索入口（委托 UnifiedSearch 等） | 索引实现细节 |
| BridgePlugin | 479 | LSPosed 插件中心入口 | 注入引擎实现 |
| BridgeCapture | 1263 | 抓包导入/通道入口（委托 CaptureBlock/BundleBlock） | 脱敏口径自定（绑构建变体） |
| BridgeBundle | 488 | 资料包打包/临时链接入口 | 绕过白名单/哈希校验 |
| BridgeShellSandbox | 574 | Shell/沙箱入口与守卫 | 无守卫直跑 |
| BridgeManifestDexEdit | 921 | Manifest/DEX 编辑入口（委托 Axml/DexTools 等） | 二进制格式实现 |
| BridgeInstall | 809 | 安装/启动入口（委托 InstallPlan） | 静默安装假成功 |
| BridgeSnapshot | 322 | 快照/回滚入口（委托 Snapshot/FileBackupStore） | 绕过冲突检测 |
| BridgeDexTools | 1226 | DEX 工具入口（委托 DexIndex/Dexlib2/Jadx/DexKit） | 分析算法实现 |
| BridgeAnalysis | 1154 | 深度分析入口（委托 DeepAnalysis/StagedAnalysis） | 结果伪造/空成功 |
| BridgeMiscUpdate | 358 | 个人版判定、更新检测等杂项 | 业务主链 |
| Bridge | 252 | 唯一具体入口类，构造与少量收口 | 新增业务方法（新方法先归层） |

## 依赖方向

- JS（app/web）→ Bridge 入口 → 各 Bridge 层（参数校验、权限/守卫、
  线程切换、结果序列化）→ 纯逻辑服务类 → 文件/网络/进程。
- 纯逻辑服务（无 Android import，可桌面单测）已独立存在 61 个类，
  含 FileTransaction、FileBackupStore、TaskRules、BuildLoop、
  CaptureBlock、DexIndex、Packer 的校验侧（Verify）等；新业务逻辑
  先落这类服务，再在 Bridge 层加薄入口，禁止把算法写进 Bridge 层。
- Bridge 层对 MainActivity 的耦合只经 `host`（构造注入）：
  命令执行、闸门、UI 回调。新增模块不得直接依赖 MainActivity，
  需要宿主能力时经 BridgeCore 已有抽象方法或独立接口，不加静态引用。
- 服务类不得反向依赖 Bridge/MainActivity；TaskStore 是少数
  Android 依赖服务（SQLite），其纯判定逻辑已抽在 TaskRules。

## 冻结规则（后续版本迁移时遵守）

1. 一次只迁一个模块，迁移前后跑 bridge 清单差异 + run_all 全量；
   清单变化必须先解释再更新基线，不硬凑数量。
2. 不在一次提交中改变全部 JS Bridge 行为；组合/接口注入替换继承
   属于后续版本专项，须有真 WebView 回归（当前 BLOCKED，见
   device_test_report），本版不做。
3. Bridge 层新增方法必须登记 BridgeDispatch.KNOWN 并进清单，
   否则阶段1 反射测试直接 FAIL（v9.1.2 已修 backup* 漏登记）。
4. 大文件（BridgeCapture/BridgeDexTools/BridgeCore/BridgeAnalysis
   均 >1100 行）下一步拆分顺序：先抽纯逻辑到服务类（可单测），
   再瘦 Bridge 入口；不按行数机械切分。

## 本阶段实际改动

- 新增本文档；阶段5 的两处小修落在服务类
  （FileTransaction journal 损坏隔离、FileBackupStore 恢复临时
  文件清理），未动 Bridge 层与 JS 接口。
- 无功能回归证据：阶段7 全量 run_all root+nobody（见
  TEST_REPORT_9.1.2 与 releases/9.1.2/logs/）。
