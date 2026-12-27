# DiPlay Rust 核心 · 会话、媒体与协议对照

0.3.32 在收包、帧时间统计和单步恢复对照的基础上增加跨事件会话状态机。Rust 用上一次的输出推进下一步，Kotlin 另行记录实际动作和结果。Kotlin 继续执行计时、发包、重连、解码和播放，Rust 对照代码没有平台资源或回调。

- 默认构建不打入 Rust 库。添加 `-PdiplayRustShadow=true` 才会构建双 ARM 的 `libdiplay_core.so`。切换构建不更改配对、音频路径或视频设置。
- `diplay-core` 为无平台依赖的纯逻辑，`diplay-jni` 提供 ABI 1 的无状态调用，`diplay-replay` 为电脑端单流回放工具。依赖均在本工作区内。
- 详细诊断的 `Receive:` 与 `Video timeline stats` 中，`rustShadow=v1` 表示已经加载，`rustChecked` 是本窗口比较次数，`rustDiff` 是不一致次数。`unavailable` 代表加载、版本或符号错误，继续使用 Kotlin。零次检查无法说明结果一致。窗口清零不重置音频序号。
- 观察到无线长等待不代表扫描就是原因。新旧核心比较需固定手机、网络、视频和音乐设置，另做直连、热点、直连对照。

## 0.3.33 的媒体调度与协议观察

[Rust 规则入口](diplay-core/src/media.rs)接收编号、标志和四个整数。Android 侧保留音频、视频、触点和协议的实际数据，用数字输入核对现有实现。普通构建没有 Rust 原生库。对照构建在开始投屏前加载；若缺少符号或版本不兼容，该进程停用媒体规则对照。网络和认证继续由现有实现处理。

| domain | 编号与 Rust 源码 | 核对点 |
|---|---|---|
| navigation | [1–9](diplay-core/src/navigation.rs) | 16 位序号、乱序等待、缺口、掩蔽和收尾 |
| video | [20–25](diplay-core/src/presentation.rs) | 队列容量、帧年龄、参考帧、突发恢复和接收等待 |
| touch | [40–41](diplay-core/src/presentation.rs) | 同手势移动合并、触点顺序变化与旧回调 |
| link | [60–62](diplay-core/src/media.rs) | iAP2 接收序号距离和确认窗口、RTSP 正文是否到齐 |

0.3.36 起，编号 9 将导航即时交付的顺序和缺口判断合为一次调用。低 2 位为交付、暂存或重复的动作编号，交付时高位为原编号 4 的结果。修复与释放暂存包仍使用各自原有的规则。新旧版本的比较次数口径不同。

0.3.37 起，Rust 对照版的页面启动头附加一行 `DiPlay mediaBase navigation=… video=… touch=… link=…`。离线检查以各域当前计数减去这一行的起始值，防止沿用同一进程内旧页面的样本。累计差异不会清零。[日志工具](../scripts/mt3561/README.md)会单独列出没有充分样本的类别。

打开详细日志后查看 `rustMedia=v1 domain=… checked=… diff=…`。累计计数按进程和类别区分，重复记录不能相加。不同类别的采样频率不同。计数在媒体活跃检查、会话结束或页面关闭时输出，不写逐帧日志。每类仅保留首个差异的数值命令，取 `replay=[media …]` 内的内容可单独回放。未出现某类样本时，应保留为未覆盖。无差异无法单独证明触控手感、导航连贯性或端到端性能提升。

[二进制属性表读取器](diplay-core/src/protocol/bplist.rs)用于合成控制报文的离线验证，最多 1 MiB、4,096 个对象、8,192 个展开引用和 32 层嵌套，保留字典次序。该读取器没有接入真实网络、配对或认证。

[Rust 协议模型](diplay-core/src/protocol/mod.rs)对合成数据验证 iAP2 同步、确认、乱序、重传及 RTSP 增量分帧。模型只保留链路元数据，RTSP 的限长与部分帧超时只用于离线模型。实际接入仅对照表中的三项数值。尚未迁移完整协议执行、认证、配对或媒体编解码。保留 Java 厂商接口，测试使用模拟 Binder 和 Parcel。

[95 组媒体和协议输入](media-cases.txt)采用 `media kind flags a b c d expected`，非法输入或差异会让回放退出并报告行号。对照时注意区分合成回放、宿主机 JNI 测试和真实车机测试。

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
cargo run --quiet --locked --offline -p diplay-replay < media-cases.txt
printf 'read 65535 100\nread 2 250000000\nframe 1 10\nframe 33333334 300000010\n' | cargo run --quiet --locked -p diplay-replay
cd ..
# Linux host JNI tests. Use the corresponding .dll or .dylib on Windows or macOS.
export DIPLAY_RUST_TEST_LIBRARY="$PWD/rust/target/debug/libdiplay_core.so"
./gradlew --no-configuration-cache -PdiplayRustShadow=true :shared:testDebugUnitTest :common:testDebugUnitTest :mobile:assembleDebug
```

没有设置宿主库路径时，JVM 的实际加载测试会跳过。Windows 的宿主库名是 `diplay_core.dll`。若要验证车机装载，需在目标设备上实际连接、打开详细诊断并复核计数。电脑端通过和 APK 内含库均无法代替车机验证。

车机复测需覆盖普通版与对照版的停止、等待 Wi-Fi、断线、重新连接和前后台交接。保留必要的 Java 厂商接口，只有在 Kotlin 替代方案通过对应硬件验证后才考虑移除。
