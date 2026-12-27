# MT3561 离线日志核查

用 Python 3.9 及以上版本，在仓库根目录执行以下命令。输入是保留启动头的本地 UTF-8 诊断导出，请勿上传原始记录。

```sh
python3 -B scripts/mt3561/compare-runs.py B.txt
python3 -B scripts/mt3561/check-rust-log.py B.txt
python3 -B scripts/mt3561/check-rust-log.py B.txt --run 2 --replay numeric.txt
python3 -B scripts/mt3561/compare-runs.py A1.txt B.txt A2.txt
```

- 先用单文件命令查看启动分组。滚动文件会重复同一个启动头，组号从 1 开始。多次启动须单独选择回放组。回放输出须使用新文件名，由 [Rust 回放工具](../../rust/README.md)读取。
- 对照版打开会话日志和详细诊断，重新启动应用并分别触发各类判定。接收与帧时间线分开判定，不能用某一类的样本填补另一类。检查范围还包括五类恢复判定、会话状态连续性及导航、视频、触控、链路。
- 运行三轮对比时固定网络、画质、操作与诊断开关，分别重启并独立导出普通版、对照版、普通版。三文件命令各取最后一次启动，身份不符或样本不足会停止计算差值。
- 从 0.3.37 起，对照版的启动头包含四类媒体的计数起点。按页面启动以来的增量确认覆盖，差异仍按进程累计。同进程重建页面时不能沿用旧样本。请保留完整启动头，日志滚动不会重置这组起点。0.3.34 到 0.3.36 的数据沿用原有计数规则。
- 同一组 APK 要使用相同提交构建。可在干净的源码树为两次 Gradle 构建传入 `-PdiplayRevision=$(git rev-parse HEAD | cut -c1-12)`。仅给对照版额外传入 `-PdiplayRustShadow=true`。未提供有效的 12 位版本标识时记录 unknown，保留单次分析。
- 退出码 0 表示所检查样本与统计条件符合要求，1 表示发现问题，2 表示命令或文件错误，3 表示证据不足。未采集的场景、尾音听感和车机性能仍需现场验证。播放尾部的信号距离仅表示已提交的非静音采样相对播放头的距离，不能推断语音内容。

本机测试可运行 `python3 -B scripts/mt3561/test_rust_log.py` 和 `python3 -B scripts/mt3561/test_compare_runs.py`。
