# CSS 选择器 id 转义与 :eq() 契约修复规格

对应 GitHub issue: https://github.com/platonai/Browser4base/issues/26

## 背景

1. `CSSSelectorUtils.generateCSSSelector` 的 `isValidCssIdent` 允许 `:` 与 `.`，导致
   `<div id="product:delivery-service">` 生成非法选择器 `#product:delivery-service`（jsoup 抛
   `SelectorParseException`），`<div id="a.b">` 生成语义错误的 `#a.b`（id=a 且 class=b）。
2. `:eq(n)`（以及 `:lt`、`:gt`、`:in-box`、`:expr` 等）只有 `PowerSelector` 支持，标准
   jsoup `Element.select` 无法解析；且 PowerSelector 对逗号拼接的多路径选择器是整体解析，
   其中一条非法会让整批返回空。

## 需求

1. `CSSSelectorUtils.isValidCssIdent(s)` 收紧为合法未转义 CSS 标识符：`-?[_A-Za-z][-_A-Za-z0-9]*`
   （不再接受 `:`、`.`），并公开为可复用 API。
2. `CSSSelectorUtils` 公开 `escapeCssIdent(value)` 与 `escapeCssAttrValue(value)` 公共工具：
   - `escapeCssIdent` 按 CSS 规则转义标点、控制字符与前导数字；
   - `escapeCssAttrValue` 转义 `\`、`"`、换行、回车、换页。
3. `generateCSSSelector`：id 合法时输出 `#id`，否则回退 `tag[id="..."]`（保持既有行为），
   类名筛选同样要求合法 CSS 标识符。
4. `PowerSelector` 新增永不抛异常的安全入口 `selectSafely`：按顶层逗号拆分查询，逐条解析，
   单条非法时记录日志并跳过该条，其余部分照常返回；非法单条返回空集合。
5. 在 `DomQueries.kt` / `FeaturedDocument.kt` 暴露 `selectSafely` 扩展入口；在
   `docs/power-dom.md` 显著说明含 `:eq` 等扩展伪类的选择器必须使用 PowerSelector / 安全入口。

## 非目标

- 不改动 `:eq` 的 0-based 计数语义，不把 `:eq` 翻译成 `:nth-child`。
- 不改动下游仓库（scent）代码。

## 验收标准

- id 含 `:`、`.`、`"`、空格时，生成的 `#id` 不再非法；用 jsoup 解析生成的选择器不抛异常。
- `escapeCssIdent` / `escapeCssAttrValue` 单元测试覆盖 `:`、`.`、空格、引号、前导数字。
- `PowerSelector.selectSafely` 对 `:eq(0)` 选择器正常工作；对逗号拼接中一条非法时仍返回合法部分结果；
  对完全非法输入返回空集合不抛异常。
- 相关模块单元测试通过。
