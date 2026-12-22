# AbstractWebDriver 状态机与 crash API 修复任务

- [x] 1. `AbstractWebDriver`：实现单调原子状态迁移（`free`/`startWork` 返回 Boolean、`retire` 保护 `QUIT`、`close` 终态）。
- [x] 2. `AbstractWebDriver`：新增 `markCrashed` / `crashReason`，`quickCheckHealthy` 增加 retired 检查。
- [x] 3. `ConcurrentStatefulDriverPool`：`poll`/`offer` 尊重状态迁移结果，避免 retired/quit/crashed driver 复活。
- [x] 4. 新增 `AbstractWebDriverStateTest` 覆盖状态机、crash、健康检查。
- [x] 5. 运行 `pulsar-browser`、`pulsar-protocol` 编译与单元测试。
