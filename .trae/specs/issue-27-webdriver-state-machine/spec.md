# AbstractWebDriver 状态机与 crash API 修复规格

对应 GitHub issue: https://github.com/platonai/Browser4base/issues/27

## 背景

`AbstractWebDriver` 的 `State` 状态机缺少终态保护：

1. `free()` / `startWork()` 无条件覆盖 `RETIRED` / `QUIT` 状态，`retire()` 可把 `QUIT` 降级为 `RETIRED`。
2. `crashed` 只有内部重置逻辑，没有任何公开 API 可进入 crashed 状态，`State`/`CRASHED` 不可达。
3. `quickCheckHealthy()` 不检查 `isRetired`，retired 且 tab 仍打开的 driver 被判定健康。
4. 同步在 `pulsar-protocol` 的 `ConcurrentStatefulDriverPool` 仍把拒绝回收的 driver 放回 standby。

## 需求

1. 状态迁移单调且原子（CAS）：
   - `free(): Boolean`：仅 `INIT/READY/WORKING -> READY`；`RETIRED/QUIT` 或 `crashed` 时拒绝并返回 `false`；仅在成功时清除 `canceled`（不再清除 `crashed`）。
   - `startWork(): Boolean`：仅 `INIT/READY -> WORKING`；`WORKING/RETIRED/QUIT` 或 `crashed` 时拒绝并返回 `false`；仅在成功时清除 `canceled`。
   - `retire()`：`QUIT` 为终态，不回退；已 `RETIRED` 时不重复写入。
   - `close()`：迁移到 `QUIT`（终态）。
2. 新增公开 API：`markCrashed(reason: String? = null): Boolean` 与只读 `crashReason: String?`；`isCrashed` 保持。
3. `quickCheckHealthy()` 增加 `isRetired` 检查，返回 `WebDriver is retired`。
4. `ConcurrentStatefulDriverPool`：`poll` 对 `startWork()` 返回 false 的 standby driver 移出并继续等待；`offer` 对 `free()` 返回 false 的 driver 走 `close(driver)`，不再放回 standby。
5. 更新类注释中的状态机说明。

## 非目标

- 不改动 `WebDriver` 公共接口方法签名。
- 不实现 Browser4 4.17 私有 pool 的全部重构，仅修复状态复活路径。

## 验收标准

- 单测覆盖：`free/startWork` 拒绝 `RETIRED/QUIT/crashed`；`retire` 不回退 `QUIT`；`markCrashed` 后 `isCrashed`、`status` 含 `CRASHED`、`quickCheckHealthy` 拒绝；`quickCheckHealthy` 对 retired 返回不可用。
- 既有 `pulsar-browser` 与 `pulsar-protocol` 编译及单元测试通过。
