# ChromeLauncher 委托启动与复用/重试修复任务

- [x] 1. 新增 `CdpEndpointProbe`（DevToolsActivePort 读取、HTTP/WS CDP 探测、统一健康端点发现）。
- [x] 2. `ChromeLauncher.commandLineContainsUserDataDir` 路径边界匹配。
- [x] 3. `ChromeLauncher` 复用/启动/重试逻辑改造（健康端点优先、失败 attempt 不清理 marker、单次失败横幅）。
- [x] 4. `ChromeLauncher.waitForDevToolsServer` 重写（daemon/UTF-8/EOF + 端点轮询 + 明确诊断）。
- [x] 5. `ChromeLauncher` 生命周期修复（closed 复位、stop 句柄 PID/未持有时不清理、isPortInUse 超时）。
- [x] 6. `ChromeDestroyer` 健康端点保护（isZombie / killProcess skipHealthyEndpoint）。
- [x] 7. 补充 `ChromeLauncherTest` / `ChromeDestroyerTest` 用例并运行 `pulsar-browser` 单元测试。
