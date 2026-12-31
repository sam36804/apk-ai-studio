# 依赖清单（v5.4.0，libs/ 实测）

构建：JDK 17、build-tools 35.0.0、android-34（build.sh 逐项校验版本，
不一致拒绝构建）；CI ubuntu-24.04 + temurin 17 + Node 20（.github/workflows/build.yml）。
无 Gradle/AGP/NDK 构建（libdexkit.so 为预编译随包）。

| 依赖 | 版本 | 许可证 | 用途 | 进 dex |
|---|---|---|---|---|
| apksigner.jar | 随 build-tools | Apache-2.0 | Packer 签名 | 是 |
| libxposed-api | 102 | Apache-2.0 | LSPosed API | 否(compileOnly) |
| libxposed-service/interface | 102 | Apache-2.0 | LSPosed 服务 | 是 |
| dexlib2 (org.smali) | 2.5.2 | BSD-3-Clause | 结构级 DEX 修改 | 是 |
| guava-android | 27.1 | Apache-2.0 | dexlib2 运行时 | 是 |
| jsr305 | 3.0.2 | Apache-2.0 | 注解 | 是 |
| jadx-core/dex-input/input-api/zip | 1.5.6 | Apache-2.0 | 只读反编译 | 是 |
| slf4j-api | 2.0.18 | MIT | jadx 日志门面 | 是 |
| gson | 2.14.0 | Apache-2.0 | jadx 运行时 | 是 |
| dexkit (org.luckypray) | 2.3.1 | 非Core Apache-2.0/Core LGPL-3.0 | 混淆定位+libdexkit.so(arm64) | 是(classes.jar) |
| flatbuffers-java | 23.5.26 | Apache-2.0 | DexKit 运行时 | 是 |
| kotlin-stdlib | 1.5.0 | Apache-2.0 | DexKit 运行时 | 是 |

许可证文件 libs/LICENSE-*.txt 与随包 app/assets/licenses/ 双份，
build.sh 缺一拒绝构建。dexkit-2.3.1.aar 原件留 libs/ 溯源，
classes.jar 抽出进 dex、libdexkit.so 只 arm64-v8a 存储不压缩入包。
维护状态：以上均为 Maven Central 官方源固定版本，无浮动版本；
升级须同步许可证、体积/方法数与探针（单 dex 方法数接近 64K 上限，
build.sh 已支持多 dex 打包）。
