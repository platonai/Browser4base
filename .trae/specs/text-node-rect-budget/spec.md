# tvN 配额防护规格（防治单元素体积爆炸）

## 背景

`tvN` 为每个文本子节点输出一条 `tvN="x y w h"`（约 25–35 字节）。当一个元素下存在大量行内文本片段，或源码缩进产生大量纯空白文本节点时，单个元素即可产生上千条 `tvN`，导致抓取 HTML 体积异常膨胀。

本规格新增两级 tvN 预算与空白过滤。预算与截断机制保留为可配置特性，默认不限制（`0`），保证每个文本元素的盒都会被计算并保存；显式配置正数上限时生效，并对被丢弃的文本盒记录数量。

## 需求

1. 新增 `TEXT_NODE_RECT_MAX_PER_ELEMENT`，默认 `0`（不限制），`>0` 时限制每元素 tvN 数量。
2. 新增 `TEXT_NODE_RECT_MAX_TOTAL`，默认 `0`（关闭），`>0` 时限制整篇文档的 tvN 总数。
3. 新增 `TEXT_NODE_RECT_SKIP_WHITESPACE`，默认 `true`：跳过可折叠的纯空白文本节点，且不占用预算。
4. `pre` / `pre-wrap` / `pre-line` / `break-spaces` 下的空白保留布局意义，不跳过。
5. 配额按文档顺序（`head` 阶段）授予：每个元素保留前 N 个符合条件的文本节点；总量上限同样按文档顺序消耗。
6. 被配额丢弃的文本盒在父元素上记录数量，序列化为 `tvt="N"`；`N` 只统计因配额丢弃的节点，不包含空白跳过与零尺寸节点。
7. 超限节点不得执行测量（`range` 模式下不得调用 `Range`），避免无谓布局开销。
8. 计数器作用域为单次 `compute()`：预算 WeakMap 与总量计数挂在 calculator 实例上，重新计算自动重置。
9. 配置同时存在于 `configs.js`、两个 loader 的 `jsInitParameters` 与 JS 测试默认配置；JS 侧对缺失/非法值使用默认值兜底。
10. 默认 `TEXT_NODE_RECT=parent` 的语义不变；元素 `vi`、`nScreen()`、`__updateStat()` 不受影响。

## 设计

### 配置

| 键 | 默认 | 语义 |
| --- | --- | --- |
| `TEXT_NODE_RECT_MAX_PER_ELEMENT` | `0` | 每元素 tvN 上限，`0` = 不限（默认） |
| `TEXT_NODE_RECT_MAX_TOTAL` | `0` | 文档 tvN 上限，`0` = 不限 |
| `TEXT_NODE_RECT_SKIP_WHITESPACE` | `true` | 跳过可折叠空白 |
| `ATTR_TEXT_NODE_VI_TRUNCATED` | `"tvt"` | 被丢弃数量属性名 |

### 执行流程

1. `head()` 遍历到文本节点时调用 `grantTextNodeRect()`：
   - 非 HTML 命名空间、可折叠空白 → 直接拒绝；
   - 读取父元素预算与文档总量，超限则 `recordDroppedTextNodeRect(parent)` 后拒绝；
   - 成功则 `count++`、`total++`，并在节点上标记 `__pulsar_tvGranted`。
2. `tail()` 只对获得配额的文本节点调用 `storeTextNodeRect()` 测量并写入父元素 `textNodeRects`，随后删除临时标记。
3. 序列化器在输出 `tvN` 后，如果父元素存在 `textNodeRectsDropped`，追加 `tvt="N"`。

### 空白判定

`_preservesWhitespace(parent)` 读取父元素 `__pulsar_nodeExt.styles["white-space"]`。为使该值可用，`calcSelfIndicator()` 在计算样式时固定追加读取 `overflow` 与 `white-space`（每元素一次，成本可忽略）。

### 边界

| 场景 | 行为 |
| --- | --- |
| 20 个文本片段，默认配置 | 输出全部 20 条，无 `tvt` |
| 20 个文本片段，`MAX_PER_ELEMENT=8` | 输出前 8 个，`tvt="12"` |
| 缩进空白 + 真实文本 | 空白不输出、不计预算、不计入 `tvt` |
| `<pre>` 空白 | 正常参与预算并输出 |
| `MAX_PER_ELEMENT=0` | 恢复不限制 |
| `MAX_TOTAL=10`，两个元素各 8 个片段 | 第一个元素 8 条，第二个元素 2 条 + `tvt="6"` |
| `range` 模式超限 | 不对超限节点创建 `Range` |
| 零尺寸文本 | 不输出 `tvN`，不计入 `tvt` |

## 非目标

- 不改变 `TEXT_NODE_RECT` 的 `parent`/`range` 语义。
- 不合并/聚合被截断文本盒，不提供逐词几何的替代编码。
- 不修改元素 `vi`、`nScreen()`、`__updateStat()` 或捕获元数据。
- 不引入按字节预算；单条 tvN 长度有界，数量上限即为体积上限。

## 验收标准

- 默认配置下每个文本元素都输出 tvN（无截断、无 `tvt`）；显式配置 `MAX_PER_ELEMENT=8` 时单元素 tvN 不超过 8，超出部分在父元素输出 `tvt="N"`，`N` 等于被丢弃数量。
- 可折叠空白不产生 tvN、不占预算、不计入 `tvt`；`pre` 空白正常输出。
- `MAX_PER_ELEMENT=0` 时不限制；`MAX_TOTAL` 跨元素按文档顺序生效。
- `range` 模式下超限节点不会创建 `Range`。
- `TEXT_NODE_RECT=parent` 的 `vi`/`tvN` 语义、元素 `vi` 与统计逻辑不变。
- JS 单元测试、两个 loader 的注入脚本测试、E2E 配额用例通过。
- 完成后经独立审查并复审通过。