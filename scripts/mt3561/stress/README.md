# 主机压力回放

此工具在 Windows 主机对照 Kotlin 策略和 Rust JNI，不需要车机。用 Gradle 构建 shared 调试类库后运行。要求具备本机离线依赖、Kotlin 2.2.10 缓存、可用的 Android SDK、JBR 及 Rust stable GNU 工具链。

```powershell
./gradlew.bat :shared:bundleLibRuntimeToJarDebug
./scripts/mt3561/stress/run-stress.ps1 -Name first -Toolchain (rustc --print sysroot)
python -B scripts/mt3561/stress/verify-stress.py ./build/mt3561-stress/first/result.txt --batches 100
```

可通过 `-Java`、`-AndroidJar`、`-KotlinCache` 覆盖默认路径。每次指定未用过的名称。默认 100 批，记录种子、构建摘要、每类核对次数、线程、堆采样、GC 及最慢批次。每批 1,000 轮会话与重连、10 万导航包、10 万个视频队列输入及 1 万个触控事件。输入为程序生成的元数据，未解码真实媒体。

连续运行可追加 `-DurationMinutes 480 -BatchPauseMs 1000`，结束后给核验工具加 `--minutes 480`。退出码 3 表示仅有阶段记录。使用同一种子可复现前缀，不同机器耗时及总批数可能不同。

另在 Rust 目录执行 `cargo run --offline --locked --release -p diplay-core --example soak`。它加速播放 12 小时的模拟时钟，验证统计、协议分片和故障清理。模拟时长和真实执行时长分开输出。
