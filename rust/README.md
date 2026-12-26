# DiPlay Rust 核心 · 会话与恢复对照

0.3.32 在收包、帧时间统计和单步恢复对照的基础上增加跨事件会话状态机。Rust 用上一次的输出推进下一步，Kotlin 另行记录实际动作和结果。Kotlin 继续执行计时、发包、重连、解码和播放，Rust 对照代码没有平台资源或回调。

- 默认构建不打入 Rust 库。添加 `-PdiplayRustShadow=true` 才会构建双 ARM 的 `libdiplay_core.so`。切换构建不更改配对、音频路径或视频设置。
- `diplay-core` 为无平台依赖的纯逻辑，`diplay-jni` 提供 ABI 1 的无状态调用，`diplay-replay` 为电脑端单流回放工具。依赖均在本工作区内。
- 详细诊断的 `Receive:` 与 `Video timeline stats` 中，`rustShadow=v1` 表示已经加载，`rustChecked` 是本窗口比较次数，`rustDiff` 是不一致次数。`unavailable` 代表加载、版本或符号错误，继续使用 Kotlin。零次检查无法说明结果一致。窗口清零不重置音频序号。
- 观察到无线长等待不代表扫描就是原因。新旧核心比较需固定手机、网络、视频和音乐设置，另做直连、热点、直连对照。

## 会话状态机

一个 Android 投屏页面对应一个 [Rust 会话状态](diplay-core/src/session.rs)，从 0 开始。平台传入事件、来源代次、重试编号、归属和阻止标志。Rust 独立推算就绪、已绑定、活跃、关闭中和停止五个阶段，以及等待 Wi-Fi、待执行重试和当前代次。连接关闭后保留原代次，进入重建和显式停止时各增长一次，停止后忽略后续事件。新页面重新绑定后台控制器。套接字、蓝牙和协议层仍由平台维护。

| 事件 | 含义 |
|---|---|
| 1、2、3 | 绑定新控制器或接管后台控制器、会话激活、会话结束 |
| 4、5 | 开始等待 Wi-Fi、消费当前等待 |
| 6、7、11 | 安排掉线重试、重试到期、取消重试。显示设置请求独立处理 |
| 8、9、10 | 开始重建、关闭完成、停止 |

详细日志格式为 `rustSession=v1 host=1 checked=1 diff=0 replay=[session 0 1 0 0 0 17] rust=17`。host 是本次进程内的顺序号。每条 replay 依次包含上一步 Rust 状态、事件、来源代次、重试编号、标志和 Kotlin 预期结果。返回值低四位为动作，零表示忽略，其余为下一个状态。取中括号内的数字命令即可离线复现。每个 host 单独核对序号和状态连续性，缺失开头或中间记录时无法确认完整一致。unavailable 表示观察器停用，原因可能是缺少原生库、符号或 ABI 不兼容。

普通版与对照版均按实际 TCP 接入对象匹配关闭事件，最后一个待握手连接关闭时才重启宽限计时。显式停止同时使首次连接等待和排队中的后台接管请求失效。正常切后台不触发停止。

## 恢复判定

| 日志 domain | 事件编号 | 对照内容 |
|---|---|---|
| retry | 1–5 | 启动重试 2、4、8、16、30 秒。配置失败立即停止，首次有效画面后连续稳定 60 秒才重置预算 |
| silence | 10 | 可见投屏连续静默 6 秒后探测，两次探测间隔至少 2.5 秒，再次重建冷却 90 秒 |
| video | 20–21 | 触控后 4 秒无画面触发探测。两次探测无效后仅记录，不中断音乐。连续拖动时每次周期只对照一次冗余输入 |
| tcp | 30–37 | 12 秒无活动提前检查，30 秒完整等待，握手前关闭的 5 秒宽限，确认监听器归属和定时器代次 |
| reconnect | 40–41 | 重连调度和执行前复核持有者、代次、菜单、停止状态及待执行任务。普通退避最多 30 秒，iAP 隧道等待 15 秒 |

检查 `rustRecovery=v1 domain=… checked=… diff=…`。计数按每个观察实例累计，不能把同一实例的多行计数相加。静默和触控的正常检查只在首次和每 30 次汇总，前 3 次差异会保留可回放的数值。未触发事件时可能没有该类日志。`unavailable` 表示加载或 ABI 检查失败，当前观察实例停用。关闭诊断会停止写日志。

从差异行取出 `replay=[…]` 内的文本，每行一条，传给 `diplay-replay`。格式为 `recovery kind flags now a b c d expected`。输入只含标量和时间，具体含义见 [retry.rs](diplay-core/src/retry.rs)、[guards.rs](diplay-core/src/guards.rs)、[tcp.rs](diplay-core/src/tcp.rs) 和 [lib.rs](diplay-core/src/lib.rs)。回放遇到无效输入或不一致会以非零状态退出并标出行号。[固定样例](recovery-cases.txt)用于回归检查，独立于车机日志。

## 验证步骤

从仓库根目录运行。使用安装了 rustfmt、Clippy 及两个 Android 目标的 Rust 稳定工具链、Python 3、Android NDK r25c、API 23。Android 构建默认使用 SDK 中的 NDK，也可以通过 `DIPLAY_NDK_PATH` 指向该 NDK。仓库不包含已编译原生库。

```sh
rustup target add aarch64-linux-android armv7-linux-androideabi
cd rust
cargo fmt --all --check
cargo clippy --workspace --locked --all-targets -- -D warnings
cargo test --workspace --locked
cargo build --locked -p diplay-jni
cargo run --quiet --locked --offline -p diplay-replay < recovery-cases.txt
cargo run --quiet --locked --offline -p diplay-replay < session-cases.txt
printf 'read 65535 100\nread 2 250000000\nframe 1 10\nframe 33333334 300000010\n' | cargo run --quiet --locked -p diplay-replay
cd ..
# Linux host JNI tests. Use the corresponding .dll or .dylib on Windows or macOS.
export DIPLAY_RUST_TEST_LIBRARY="$PWD/rust/target/debug/libdiplay_core.so"
./gradlew --no-configuration-cache -PdiplayRustShadow=true :shared:testDebugUnitTest :common:testDebugUnitTest :mobile:assembleDebug
```

没有设置宿主库路径时，JVM 的实际加载测试会跳过。Windows 的宿主库名是 `diplay_core.dll`。若要验证车机装载，需在目标设备上实际连接、打开详细诊断并复核计数。电脑端通过和 APK 内含库均无法代替车机验证。

车机复测需覆盖普通版与对照版的停止、等待 Wi-Fi、断线、重新连接和前后台交接。保留必要的 Java 厂商接口，只有在 Kotlin 替代方案通过对应硬件验证后才考虑移除。
