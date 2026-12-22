# ChromeLauncher 委托启动与复用/重试修复规格

对应 GitHub issue: https://github.com/platonai/Browser4base/issues/28

## 背景

委托/中继启动 Chromium 时，子进程立即以 0 退出，真实浏览器继续在同一 `--user-data-dir` 运行并写出
`<userDataDir>/DevToolsActivePort`。当前 `ChromeLauncher`：

1. 只从子进程 stdout 匹配 `DevTools listening on`，且子进程退出即停止读取；
2. 复用判断依赖记录的（已死亡）子进程 PID，并清理仍存活浏览器的 marker；
3. 重试循环每次 `ChromeDestroyer.killProcess()` 按子目录子串杀进程，可能杀掉健康浏览器；
4. `isZombie()` 在 marker 存在且记录 PID 死亡时把健康浏览器误判为僵尸；
5. 失败诊断信息丢失 “Opening in existing browser session” 线索，`isActive=false` 时静默返回 0；
6. 读取线程非 daemon、Windows 硬编码 GBK、每次失败都输出 kill-browsers 横幅；
7. `close()` 的 `closed` 一次性标志 `launch()` 不复位；`stop()` 依赖 PID 文件做兜底查杀；
   失败 catch 调用 `stop()` 会清掉其他会话/存活浏览器的 marker 与临时 UDD。

## 需求

1. 新增内部 `CdpEndpointProbe`：
   - 读取 `<userDataDir>/DevToolsActivePort`（第一行端口、第二行浏览器 WS 路径）；
   - 以带 800ms 超时的 `/json/version` HTTP 探测或（仅有 WS 路径时）WebSocket 101 握手验证 CDP 可达；
   - 提供 `findHealthyEndpoint(userDataDir, portFile)` 统一健康端点发现。
2. `ChromeLauncher`：
   - 启动前先检查健康端点，健康则直接复用/接管，不做僵尸查杀；
   - `checkExistingChromeProcess` 复用门槛改为「端点可达且响应 CDP」，不再要求记录 PID 存活；
   - 采纳端点时写入 port/CDP URL marker；
   - 重试前若发现健康端点则直接采纳；调用 `killProcess(skipHealthyEndpoint = true)`，仅当端点不健康时才清理进程；
   - `waitForDevToolsServer`：读取线程为 daemon、UTF-8、读到 EOF 不因子进程退出提前结束；主线程同时轮询
     `DevToolsActivePort`/CDP 端点（子进程退出后再给 5s 端点出现宽限期）；失败消息区分「子进程退出 0 但无端点」/
     「profile 被占用」/常规失败并保留真实原因；
   - 每次失败不再单独输出 `logChromeFailedToStart`，改为整次 launch 失败后输出一次；
   - `launchChromeProcess` 在 context 非活跃/线程中断时抛出明确 `ChromeLaunchException`，不再静默返回 0；
   - 失败 attempt 只销毁本次启动的进程句柄，不清 marker/不清理上下文临时目录；
   - `launch()` 开始时复位 `closed` 标志；
   - `stop()` 使用捕获进程句柄的 PID 兜底；未由本 launcher 启动（`process == null`）时不清 marker/上下文文件；
   - `isPortInUse` 增加连接超时；
   - `commandLineContainsUserDataDir` 改为路径边界匹配（避免 `cx.001` 误杀 `cx.0011`、`PULSAR_CHROME` 误杀 `PULSAR_CHROME_OLD`）。
3. `ChromeDestroyer`：
   - `isZombie()` 在 profile 发布健康 CDP 端点时返回 false；
   - `killProcess(candidatePids, skipHealthyEndpoint)` 支持健康端点保护。

## 非目标

- 不改动浏览器选择/启动参数默认值逻辑。
- 不实现 Browser4 侧 `DefaultBrowserFactory` 的完整改造。

## 验收标准

- 单测覆盖：`DevToolsActivePort` 解析；HTTP `/json/version` 探活；仅有健康端点（无存活 PID marker）时
  `checkExistingChromeProcess` 返回该端口；`commandLineContainsUserDataDir` 边界测试；
  健康端点存在时 `isZombie()` 为 false。
- `pulsar-browser` 单元测试通过（含既有的 ChromeLauncher/ChromeDestroyer 测试）。
