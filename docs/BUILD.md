# 构建 DiPlay-Lite

准备 JDK 25、Git、Python 3，以及 Android SDK Platform `37.0`、Build-Tools `36.0.0` 和 NDK r25c（`25.2.9519653`）。设置 `JAVA_HOME` 和 `ANDROID_HOME` 后在仓库根目录运行命令。也可以在本地的 `local.properties` 配置 Android SDK 路径。Gradle wrapper 使用 9.8.0，首次构建会拉取固定版本的 Opus 和 lwIP 源码。

```sh
./gradlew :mobile:assembleDebug
```

Windows PowerShell 使用 `./gradlew.bat :mobile:assembleDebug`。如果 NDK r25c 安装在 SDK 目录以外，可用环境变量 `DIPLAY_NDK_PATH` 指定该版本的目录。

主应用产物位于 `mobile/build/outputs/apk/debug/mobile-debug.apk`，应用 ID 为 `com.shihab.diplay.mt3561test`。源码 Debug 构建用于开发和测试界面。建立实际 CarPlay 会话还需要已获授权的运行时认证输入。本地车测包使用独立签名，覆盖安装要求签名一致。

项目检查使用以下命令。

```sh
./gradlew --no-configuration-cache \
  :shared:testDebugUnitTest :common:testDebugUnitTest :home:testDebugUnitTest \
  :mobile:lintDebug :home:lintDebug :maphost:lintDebug \
  :mobile:assembleDebug :home:assembleDebug :maphost:assembleDebug
```

`:home` 和 `:maphost` 是共享模块的样例与回归检查入口。主应用使用 `:mobile`。
