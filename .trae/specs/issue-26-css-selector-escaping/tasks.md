# CSS 选择器 id 转义与 :eq() 契约修复任务

- [x] 1. `CSSSelectorUtils`：收紧 `isValidCssIdent`，公开 `escapeCssIdent` / `escapeCssAttrValue`，类名筛选使用合法标识符判断。
- [x] 2. `PowerSelector` 增加 `selectSafely`（顶层逗号拆分、逐条降级、永不抛异常）。
- [x] 3. `DomQueries` / `FeaturedDocument` 暴露 `selectSafely`；`docs/power-dom.md` 补充 `:eq` 等扩展伪类契约说明。
- [x] 4. `CSSSelectorUtilsTest` 增加 id 含 `:`、`.`、`"`、空格及转义工具用例，并用 jsoup 校验可解析。
- [x] 5. `pulsar-dom` 增加 `PowerSelector.selectSafely` 降级用例。
- [x] 6. 运行 `pulsar-browser` 与 `pulsar-dom` 单元测试。
