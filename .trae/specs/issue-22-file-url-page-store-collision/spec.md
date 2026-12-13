# file: 页面存储路径冲突修复规格

对应 GitHub issue: https://github.com/platonai/Browser4base/issues/22

## 背景

同一目录下的两个 `file:` 页面（如 `D:\probe\a.html`、`D:\probe\b.html`）在文件后端的 page store 与
导出目录中都落到同一个路径，后写覆盖先写；随后按 `b.html` 导出得到的是 `a.html` 的内容，且不报错。

根因（已在代码中核实）：

- 存储键本身是区分的：`WebDb` 使用 `URLUtils.normalizedUrlAndKey` → `URLUtils.reverseUrl(URL)`，
  `reverseUrl` 会拼上 path，因此 `file:` 页面的 key 不同（[URLUtils.kt](../../../pulsar-core/pulsar-common/src/main/kotlin/ai/platon/pulsar/common/urls/URLUtils.kt#L770-L798)）。
- 冲突发生在**落盘路径**：`FileBackendPageStore.getPersistPath` 的目录名来自 `AppPaths.fromHost(url)`，
  文件名来自 `AppPaths.fromUri(url, "", suffix)`（[FileBackendPageStore.kt](../../../pulsar-core/pulsar-persist/src/main/kotlin/ai/platon/pulsar/persist/gora/FileBackendPageStore.kt#L189-L200)）。
- 这两个函数都依赖 `URLUtils.getURLOrNull2`，其实现是 `spec?.toHttpUrlOrNull()?.toUrl()`，
  **只认 http(s)**；`file:` 返回 null，于是目录退化为 `unknown`、文件名退化为 `unknown` + suffix（连 md5 都没有）。
- 结果：所有 `file:` 页面共用 `store/unknown/unknown.html`；`readHtml` 又会用请求 URL 重新包装页面，
  形成“内容来自 a、URL 标记为 b”的静默替换。`AppFiles.export` 的导出路径同样依赖这两个函数，
  因此导出侧也一起冲突。

## 需求

1. `AppPaths.fromHost(URL)` / `fromHost(String)`：对**无 authority 但带 scheme** 的 URL（至少 `file:`），
   用 scheme（小写）作为路径成分，不再一律退化为 `unknown`。
2. `AppPaths.fromUri`：在保持文件名形如 `<component>-<md5(原始 uri)><suffix>` 的前提下，
   对上述 URL 产出唯一文件名；不同 `file:` URL 的路径必须不同。
3. http(s) 的命名行为**字节不变**（已有测试固定了 `example-com-<md5>` 等期望值）。
4. 新增 `AppPaths.fromUriOrNull(uri, prefix, suffix)`：无法映射到唯一文件名时返回 `null`；
   `fromUri` 保持不变，仍回退为 `"${prefix}unknown$suffix"`（其他调用点依赖该回退）。
5. `FileBackendPageStore.getPersistPath`：路径一律按**规范化 URL**（`URLUtils.normalizeOrNull`）派生，
   使写入时的 `file:/D:/a.html` 与从反向 key 还原出的 `file:///D:/a.html` 落到同一文件；
   无法得到唯一文件名时**显式抛错**（`IllegalArgumentException`，消息包含 url），
   不再静默落到 `unknown<ext>` 与他人共用一个文件。
   这是 issue 第 2 点（“不得返回别的页面”）在本仓库内的落地方式：修复后路径按 URL 唯一，
   已可解析的 URL 不存在静默替换；仅剩“根本无法解析成 URL”的输入，此时读/写一律报错。
6. `FileBackendPageStore.newSuccessPage`（仅有 html 文件时的回退读取）需要设置
   `originalContentLength`，否则 `contentLength` 恒为 -1，函数内既有的 `require(contentLength ==
   content.size)` 必然失败——该回退路径此前从未被覆盖。此修复保证“按 URL 各自读回各自 HTML”可验证。
7. 不新增依赖，不修改存储键（`reverseUrl`），不迁移历史 `store/unknown/` 下的旧文件。

## 非目标

- 不修改另一个仓库里的 CLI `webdb export` 命令；本仓库只负责让其依赖的路径派生与落盘不再冲突。
- 不为可解析 URL 增加“存储内容里的 `normalizedURI` 与请求 URL 比对”的运行时校验：
  该链接由 `JsoupParser` 在解析期注入，原始 `page.content` 中并不保证存在，
  真正可靠的比对需要额外落盘元数据，超出本 issue 范围。
- 不放宽 `URLUtils.getURLOrNull2` 的 http(s) 语义（其调用点依赖“是不是 http URL”的判断）。

## 验收标准

- `AppPaths.fromHost("file:///D:/probe/a.html") == "file"`；`fromHost("invalid-url") == "unknown"`（不变）。
- `AppPaths.fromUri("file:///D:/probe/a.html", "", ".html")` 与 b 版本不相等，且分别等于
  `file-<md5(a)>.html` / `file-<md5(b)>.html`。
- `AppPaths.fromUri("invalid-url")` 仍为 `unknown`；`AppPaths.fromUriOrNull("invalid-url")` 为 `null`。
- `FileBackendPageStore`：同一目录下写入两个 `file:` 页面后，存在两个不同文件；用新的 store 实例
  从磁盘按各自 URL 读回时（html 回退路径），各自拿到自己的内容。
- 对 `D:\probe\a.html` 这类无法映射的输入，`getPersistPath` 抛 `IllegalArgumentException`。
- `getPersistPath("file:/D:/probe/a.html", ".html")` 与 `getPersistPath("file:///D:/probe/a.html", ".html")`
  返回同一路径（写入/回读一致）。
- 相关单元测试在默认 profile 下可运行（不需要浏览器/网络/Docker）：
  `./mvnw test -pl pulsar-core/pulsar-persist`、`./mvnw test -pl pulsar-core/pulsar-core-tests/pulsar-common-tests`。