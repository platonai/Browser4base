# 文本节点矩形 opt-in 测量规格（issue #21 方案 A）

## 背景

issue #21 指出：抓取序列化中的 `tvN` 被文档描述为“文本节点矩形”，实际是父元素 `vi` 的重复——`NodeOps.getRect()` 对非元素节点回落到 `parentElement`。多行段落、表格单元格、行内 `<span>` 因此无法做行级定位、高亮或 OCR 行几何，同时每个 `tvN` 都是冗余载荷。

本规格实现该 issue 的方案 A：新增 opt-in 配置，用 `Range` 测量文本节点自身盒。实现过程中发现当前 4.12 快照存在一个前置缺陷：`tail()` 先访问子节点、后访问父节点，且子节点在自身 `tail` 结束时删除 `__pulsar_nodeExt`，导致父元素读不到文本子节点的矩形，`tvN` 实际不会输出。本规格同时修复该数据流，使 `parent` 模式恢复 4.11.x 的语义，`range` 模式才有可测量的基础。

## 需求

1. 新增运行时配置键 `TEXT_NODE_RECT`，取值 `"parent"` | `"range"`，默认 `"parent"`。
2. 修复 `tail()` 的数据流缺陷：文本节点的矩形必须在其自身 `tail` 中写入父元素的 vi 数据，避免被父元素读取前删除。
3. `"parent"` 模式下每个文本节点的 `tvN` 等于父元素派生框（4.11.x 的文档语义）。
4. `"range"` 模式下，每个文本节点的盒为 `Range.selectNodeContents(node).getClientRects()` 所有有效矩形的并集，并转换为 document 坐标（`+ scrollX/scrollY`）。
5. 每个文本节点仍最多输出一个 `tvN`；无矩形、零尺寸或测量异常时不输出该属性，且不得中断整次捕获。
6. 不修改 `NodeOps.getRect()`；`nScreen()`、`__updateStat()`、`isVisible()`、`isOverflowHidden()` 以及元素自身 `vi` 的语义保持不变。
7. 文本节点仍不携带 `vi`；`body` 仍标记 `box-space="document"`；序列化器（`serializeAnnotatedHTML`）无需改动。
8. 配置键同时存在于 `configs.js` 默认配置、两个 script loader 的初始化参数以及 JS 测试默认配置中。
9. loader 的默认参数不得覆盖调用方通过 `addInitParameter` 提前显式设置的值（默认值使用 `putIfAbsent` 语义）。
10. `iframe` 子树沿用现有遍历跳过逻辑；非 HTML 命名空间元素不参与 `range` 测量。
11. 配置为进程级静态参数（与现有 `ATTR_*` 参数一致）；修改后需重新加载/注入脚本，测试可直接修改 `__pulsar_CONFIGS`。

## 设计

### 配置通道

`BrowserSettings` → `dualWorldScriptLoader` / `scriptLoader` → `jsInitParameters` → 生成的 `let __pulsar_CONFIGS = {...}` → isolated world 中的 `__pulsar_utils__.getConfig()`。

注意：`getConfig()` 返回注入的 `__pulsar_CONFIGS`，不与 `__pulsar_DEFAULT_CONFIGS` 合并，因此两个 loader 都必须注入该键。

### 测量函数

在 `dom_rect.js` 新增 `__pulsar_utils__.getTextNodeDocumentRect(node)`：

- 仅接受 `TEXT_NODE`，其他类型返回 `null`；
- 文本清洗后为空（纯空白）返回 `false`；
- 用 `try/catch` 包裹 `Range` 调用，异常返回 `false`；
- 过滤 `width <= 0 || height <= 0` 的矩形，对其余矩形求 `left/top/right/bottom` 并集；
- 无有效矩形返回 `false`；
- 最终加上 `window.scrollX/scrollY`，返回 `DOMRect`。

不得修改现有 `getTextNodeClientRect()`（仍返回首个矩形）和 `getDocumentRect()` 的通用语义。

### tail 数据流与测量分支

`__pulsar_NodeFeatureCalculator.tail()` 采用两遍遍历：先对全部节点执行 `head()`，再逆序执行 `tail()`。子节点先于父节点执行 `tail()`，且每个节点在自身 `tail` 末尾删除 `__pulsar_nodeExt`，因此父元素此刻读不到文本子节点的矩形——这正是当前 `tvN` 丢失的原因。

实现改为：

- 文本节点在自己的 `tail()` 中调用 `storeTextNodeRect()`：按配置计算矩形，按 `childNodes` 索引写入父元素的 `_viDataMap.textNodeRects`；
- 父元素 `tail()` 只写入 `vi`/`elementData`，`_storeViData()` 的浅合并保留已写入的 `textNodeRects`；
- `parent` 模式使用 `nodeExt.rect`（父元素派生框）；`range` 模式使用 `getTextNodeDocumentRect(node)`；
- 非 HTML 命名空间父元素直接跳过（其序列化走 `outerHTML`，不输出 `tvN`）；
- `nodeExt.rect` 仍供隐藏/溢出判定使用；`range` 结果不再做 `adjustDOMRect()` 的 `maxWidth` 裁剪。

### 边界语义

| 场景 | `parent`（默认） | `range` |
| --- | --- | --- |
| 多行段落 | 每个文本节点等于父框 | 单个 `tvN` 为所有行矩形并集 |
| 表格单元格 / 行内 `span` | 等于容器框 | 等于文本实际排布盒 |
| `display:none` | 可能输出父框 | 无矩形，省略属性 |
| `display:contents` | 等于最近有盒祖先 | 等于文本自身盒 |
| 纯空白文本 | 输出父框 | 省略 |
| `iframe` 子树 | 遍历跳过 | 同左 |
| SVG/MathML 文本 | 不参与序列化注释 | 不测量 |
| 零尺寸文本 | 可能回落到父框 | 省略属性 |
| `overflow:hidden` 祖先 | 宽度按 `maxWidth` 裁剪 | 保留 Range 裁剪结果，不二次裁剪 |

## 非目标

- 不实现方案 B（关闭/移除 `tvN` 的开关或仅文档化兼容数据）。
- 不引入 per-`BrowserSettings` 的配置通道，本期沿用进程级静态参数。
- 不提供“首个矩形”选项；多矩形统一取并集。
- 不对 `range` 结果做 `maxWidth` 二次裁剪。
- 不修改 `VI_COMPRESSION`、元素 `vi`、`nScreen()`、统计计数器。
- 不修改 Browser4 产品仓库（消费方）代码。
- 不新增文档文件；配置说明以代码注释与 KDoc 为准。

## 验收标准

- 默认配置下，每个文本节点的 `tvN` 等于其父元素 `vi`（恢复 4.11.x 语义），且元素 `vi` 的取值与当前版本一致。
- `TEXT_NODE_RECT=range` 时，多行段落的 `tvN` 等于页面内 `Range.getClientRects()` 并集（document 坐标，扣除 `scrollY` 后一致，允许取整误差）。
- 文本节点仍无 `vi`；`body` 仍带 `box-space="document"`。
- 零矩形、纯空白、`display:none`、`iframe` 子树、非 HTML 命名空间场景不抛出异常，且按上表省略或跳过。
- `nScreen()` / `__updateStat()` 结果与当前版本一致。
- `addInitParameter("TEXT_NODE_RECT", "range")` 能在 loader 生成脚本中生效；未显式设置时默认值为 `"parent"`。
- JS 单元测试与 `pulsar-browser` 模块单元测试通过；集成/E2E 文本矩形用例通过。
- 完成后经独立审查，问题修复并复审通过。