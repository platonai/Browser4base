# recoverUnmanagedPages 按 target 校验 WebSocket 规格

对应 GitHub issue: https://github.com/platonai/Browser4base/issues/18

## 背景

`attach --cdp`（`WebSocketChromeImpl`）后调用 `browser_tabs action=list` 会 hang。根因是
`PulsarBrowser.recoverUnmanagedPages0()` 为 Chrome 报告的每个 `page` target 都创建 driver 并直接写入
`drivers` map，但没有验证该 driver 背后的 per-target WebSocket 是否真的能响应 CDP 命令。Chrome 会接受
这类 target 的新 WebSocket 握手（`isOpen = true`），但内部可能不再把命令派发给渲染进程，于是后续
`title()` / `currentUrl()` / `evaluate()` 每个死 tab 都要等满 `config.readTimeout`（约 30s），呈 N×30s。

正常启动（`ChromeImpl`）时 tab 由 Browser4 自己新建，永远是活的，所以问题只在 attach 场景放大。

## 需求

1. recover 路径在创建 driver 之后、加入 `drivers` map 之前，必须对 per-target
   WebSocket 发一次真实 CDP 命令做健康探测：`BrowserProtocol.isPageAlive()`（`Page.getFrameTree`），
   超时由常量 `PulsarBrowser.PAGE_PROBE_TIMEOUT` 定义（**1s**，代码、本 spec 与实现共用一个口径；
   `dc145cf8c` 的 commit message 写作 2s 属笔误，以常量为准）。
2. 探测失败时：不注册该 driver（返回 `null`），只关闭 per-target WebSocket（`browserProtocol.close()`）；
   绝不调用 `driver.close()`——它会在同一条死 WS 上执行 `stop()` → `navigate(about:blank)`，
   从而阻塞到传输层超时（约 30s）。同时调用 `ChromeService.discardDevTools(tab)` 清掉按 tab id
   缓存的 devtools 客户端，否则退避后的重试会复用已关闭的客户端。
3. 探测成功时：按原逻辑注册 driver，设置 `isRecovered = true`，加入 `mutableRecoveredDrivers`，
   并调用 `addToDriverTree(driver)`——与 `newDriverIfAbsent()` 保持一致，否则 recovered driver 的
   `opener` 恒为 null、父页 `outgoingPages` 丢失子页。
4. 探测失败**不是永久拉黑**：按 tab id 记录连续失败次数，并以指数退避重试
   （`PAGE_PROBE_BACKOFF_BASE` = 1s 起，每次翻倍，上限 `PAGE_PROBE_BACKOFF_MAX` = 60s）。
   这样后台节流/高负载下偶发一次超时的活 tab 仍会被重新探测，真正死掉的 tab 也不会在每轮
   `maintain()` 都付出一次探测成本。
5. 每轮恢复用当前 `listTabs()` 的 id 收敛失败状态（`retainAll`），Chrome 不再上报的 tab 立刻遗忘；
   浏览器关闭时清空全部状态。
6. 正常 `newDriver()` 路径行为不变，不做额外探测。
7. 探测失败不抛出到调用方：`recoverUnmanagedPages()` 依旧只记录日志，不影响上层列表操作。
8. 整个恢复循环只进入一次 `runBlocking`（而不是每个 tab 一次），探测返回后复查 `isClosed`：
   若浏览器在探测期间被关闭，则关闭协议、`discardDevTools`，不写回 `mutableDrivers`。
   注意 `AbstractBrowser.closed` 是 private 且 `PulsarBrowser.close()` 不调用 `super.close()`，
   因此必须在本类声明 `override val isClosed get() = closed.get()`，否则该复查恒为 false（死代码）。
9. `RobustRPC.invokeWithRetry` 不得吞掉协程取消：per-call 的 `withTimeoutOrNull` 到期后必须让取消
   向上传播，否则重试循环里的健康检查会把取消转成 `WebDriverUnavailableException`，
   `currentUrl()` / `title()` 的降级就会变成抛异常。
10. 单个 tab 的建连/注册异常（如 `createDevTools` 抛 `WebDriverException`）只记日志并跳过该 tab，
    不中断本轮剩余候选；只捕获 `Exception`，`Error` 与协程取消继续向上传播。
11. **attach 模式下 `close()` 保留用户 tab（已确认的新行为）**：`close()` 先置 `closed`（`isClosed` 绑定本类
    标志），因此 `doClose() → closeDrivers() → destroyDriver() → closeTab()` 会因 `isActive == false`
    提前返回，不再通过 CDP 关闭 tab。attach 模式（`WebSocketChromeImpl` / `ChromeImpl(port)`，无 launcher）
    下 tab 属于用户浏览器，关闭 Browser4 会话不得关闭它们；托管 Chrome 仍由 `doClose()` 末尾的
    `launcher.close()` 终止并带走全部 tab。

## 非目标

- 不在调用侧做 per-call 超时降级（issue 中的方案 B，已由其他改动覆盖）。
- 不扩展 `quickCheckHealthy()` 为可选的 CDP ping（issue 中的方案 C）。
- 不做页面级"复活"（reload/重新导航）；退避重试只针对探测本身，tab 是否可用最终由 Chrome 决定。

## 验收标准

- 死 target（per-target WS 握手成功但不回包）不被加入 `drivers`，且该 target 上只发送过一次探测命令
  （不发送 `Page.navigate` / `Page.stopLoading` 等关闭期命令）。
- 存活 target 正常注册为 `PulsarWebDriver`，`isRecovered == true`；回包是**异步**到达时同样能注册。
- 超过探测超时后才到达的回包不会造成注册或僵尸条目。
- 退避窗口内不重复探测；退避到期后会重新探测；探测失败状态在 tab 消失或浏览器关闭后被清除。
- 混合场景下只有存活 target 被注册。
- recovered driver 有 `opener`，且父页 `outgoingPages` 包含它。
- 探测进行中 `close()`：不注册 driver，devtools 缓存项被清理，不记录失败。
- 单个 tab 建连失败不影响同轮其他 tab。
- attach 模式 `close()` 后，用户 tab 没有被 `Target.closeTarget` / `chrome.closeTab` 关闭（仍保留在 Chrome 中），
  但 driver 已全部销毁。
- `currentUrl()` / `title()` 在页面不响应时按 2s 超时降级返回（`navigateUrl` 或空串）。
- 模拟按下 Shift 的 keyDown 若 dispatch 失败，Shift 不会残留在按下状态。
- 新增测试为纯单元测试，不需要浏览器、网络或外部服务（默认 profile 下可运行）。
- `pulsar-browser` 模块单元测试通过。
