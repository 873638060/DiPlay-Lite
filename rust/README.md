# DiPlay Rust 核心 · 第一阶段

0.3.30 提供可选的接收统计对照。Kotlin 继续执行连接、发包、解码和播放，Rust 独立判断读取是否达到 250 ms、16 位序号缺口、重复与迟到包、同一对源帧与到达帧的额外等待。仅交换基本类型的元数据，JNI 不接收音视频数据、设备标识或认证材料。

- 默认构建不打入 Rust 库。添加 `-PdiplayRustShadow=true` 才会构建双 ARM 的 `libdiplay_core.so`。切换构建不更改配对、音频路径或视频设置。
- `diplay-core` 为无平台依赖的纯逻辑，`diplay-jni` 提供 ABI 1 的无状态调用，`diplay-replay` 为电脑端单流回放工具。依赖均在本工作区内。
- 详细诊断的 `Receive:` 与 `Video timeline stats` 中，`rustShadow=v1` 表示已经加载，`rustChecked` 是本窗口比较次数，`rustDiff` 是不一致次数。`unavailable` 代表加载、版本或符号错误，继续使用 Kotlin。零次检查无法说明结果一致。窗口清零不重置音频序号。
- 观察到无线长等待不代表扫描就是原因。新旧核心比较需固定手机、网络、视频和音乐设置，另做直连、热点、直连对照。

## 验证步骤

从仓库根目录运行。使用安装了 rustfmt、Clippy 及两个 Android 目标的 Rust 稳定工具链、Python 3、Android NDK r25c、API 23。Android 构建默认使用 SDK 中的 NDK，也可以通过 `DIPLAY_NDK_PATH` 指向该 NDK。仓库不包含已编译原生库。

```sh
rustup target add aarch64-linux-android armv7-linux-androideabi
cd rust
cargo fmt --all --check
cargo clippy --workspace --locked --all-targets -- -D warnings
cargo test --workspace --locked
cargo build --locked -p diplay-jni
printf 'read 65535 100\nread 2 250000000\nframe 1 10\nframe 33333334 300000010\n' | cargo run --quiet --locked -p diplay-replay
cd ..
# Linux host JNI tests. Use the corresponding .dll or .dylib on Windows or macOS.
export DIPLAY_RUST_TEST_LIBRARY="$PWD/rust/target/debug/libdiplay_core.so"
./gradlew --no-configuration-cache -PdiplayRustShadow=true :shared:testDebugUnitTest :mobile:assembleDebug
```

没有设置宿主库路径时，JVM 的实际加载测试会跳过。Windows 的宿主库名是 `diplay_core.dll`。若要验证车机装载，需在目标设备上实际连接、打开详细诊断并复核计数。电脑端通过和 APK 内含库均无法代替车机验证。

后续依次比较启动超时与恢复策略、无线会话状态机、媒体调度和协议解析。保留必要的 Java 厂商接口，只有在 Kotlin 替代方案通过对应硬件验证后才考虑移除。
