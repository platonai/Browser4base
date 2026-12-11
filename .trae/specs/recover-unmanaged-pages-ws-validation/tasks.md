# recoverUnmanagedPages 按 target 校验 WebSocket 任务

- [x] 1. 在 `BrowserProtocol` 增加 `isPageAlive()`（`Page.getFrameTree`，page 级命令，适用于 per-tab 连接）。
- [x] 2. 在 recover 分支加入 `PAGE_PROBE_TIMEOUT`（1s）超时的 `isPageAlive()` 探测。
- [x] 3. 探测失败时只关闭 per-target WebSocket，不注册 driver，不调用 `driver.close()`。
- [x] 4. 失败状态改为"连续失败计数 + 指数退避"（1s 起、翻倍、上限 60s），不再永久拉黑 tab。
- [x] 5. 每轮恢复用 `listTabs()` 的 id 收敛失败状态；浏览器关闭时清空。
- [x] 6. 探测失败路径调用 `ChromeService.discardDevTools()` 清理缓存的已关闭客户端。
- [x] 7. 整个恢复循环只进入一次 `runBlocking`，探测返回后复查 `isClosed`。
- [x] 7a. `isClosed` 改成本类 `closed`（`override val isClosed get() = closed.get()`），关闭分支同样 `discardDevTools`。
- [x] 7b. 恢复成功后调用 `addToDriverTree(driver)`，与 `newDriverIfAbsent` 对齐。
- [x] 7c. 循环内 per-tab `try/catch (Exception)`：单个 tab 建连失败只记日志并跳过。
- [x] 7d. `doClose()` 注释改写：说明 attach 模式 `close()` 保留用户 tab，托管 Chrome 由 `launcher.close()` 兜底。
- [x] 7e. 新增用例固定"attach 模式 close 后 tab 未被 CDP 关闭"。
- [x] 7f. 测试确定性：`driverIsNotRegisteredWhenBrowserClosesMidProbe` 用 gate 保证"探测中关闭"；`lateResponseAfterTimeoutIsIgnored` 使用不取消 pending 回复的 fake 并等待真实迟到回包。
- [x] 8. 新增 `PulsarBrowserRecoverUnmanagedPagesTest`：覆盖死 target 跳过、异步回包注册、超时后才到的回包、退避窗口/重试、状态收敛与关闭清理、`currentUrl()`/`title()` 超时降级。
- [x] 9. `EmulationHandler`：Shift keyDown 纳入 try 并在失败时回滚 `pressedModifiers`/`pressedKeys`。
- [x] 10. `EmulationHandler`：合并 `typePrintableChar` 与 `pressShiftedPrintableChar` 为单一插入路径。
- [x] 11. `EmulationHandler`/`EmulationHandlerTest` 恢复为 LF 行尾。
- [x] 12. 运行 `./mvnw test -pl pulsar-core/pulsar-browser` 验证受影响模块测试通过。
