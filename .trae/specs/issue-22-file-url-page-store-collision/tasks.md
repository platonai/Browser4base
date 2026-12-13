# file: 页面存储路径冲突修复任务

- [x] 1. `AppPaths.fromHost(URL)`：host 为空时返回小写 scheme（空则仍 `unknown`），http(s) 分支逻辑不变。
- [x] 2. `AppPaths` 增加私有 `pathComponentOrNull(url: String)`：先按 http(s) 解析（保持原行为），
      失败时用 `URI` 取 scheme；无 scheme 返回 null。
- [x] 3. `AppPaths.fromHost(String)` 改为 `pathComponentOrNull(url) ?: "unknown"`。
- [x] 4. 新增 `AppPaths.fromUriOrNull(uri, prefix, suffix)`；`fromUri` 委托它并保留 `unknown` 回退。
- [x] 5. `FileBackendPageStore.getPersistPath`：按 `URLUtils.normalizeOrNull` 派生路径（写入/回读拼写一致），
      无法得到唯一文件名时抛 `IllegalArgumentException`。
- [x] 6. `FileBackendPageStore.newSuccessPage`：设置 `originalContentLength`，让 html-only 回退读取通过既有 `require`。
- [x] 7. `AppPathsTest` 增加 file: 用例（fromHost/fromUri 唯一性、fromUriOrNull 为 null、invalid-url 回退不变）。
- [x] 8. `TestFileBackendStore` 增加用例：同一目录两个 `file:` 页面路径不同且各自内容可读回。
- [x] 9. `TestFileBackendStore` 增加用例：无法映射的 URL 在 `getPersistPath` 处显式抛错。
- [x] 10. 运行 `./mvnw test -pl pulsar-core/pulsar-common`、`-pl pulsar-core/pulsar-persist`、
      `-pl pulsar-core/pulsar-core-tests/pulsar-common-tests`，全部通过。
- [x] 11. 提交独立代码审查；按意见修复写入/回读拼写不一致（`file:/D:/a.html` vs `file:///D:/a.html`）
      并补 avro 路径断言后复审通过。