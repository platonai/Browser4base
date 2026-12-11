# 文本节点矩形 opt-in 测量任务

- [x] 1. 在 `pulsar-core/pulsar-browser/src/main/resources/js/configs.js` 的 `__pulsar_DEFAULT_CONFIGS` 增加 `TEXT_NODE_RECT: "parent"`；同步更新 `src/test/js/test-helper.js` 中两处 `__pulsar_CONFIGS` 默认对象。
- [x] 2. 在 `dom_rect.js` 新增 `__pulsar_utils__.getTextNodeDocumentRect(node)`：Range 矩形并集、零尺寸/纯空白/异常返回 `false`、结果加滚动偏移，并补充 KDoc。
- [x] 3. 修复 `feature_calculator.js` 的 `tail()` 数据流：文本节点在自身 `tail` 中调用 `storeTextNodeRect()` 写入父元素 `textNodeRects`，父元素 `tail` 只写 `vi`/`elementData`，并按 `TEXT_NODE_RECT` 分支选择父框或 Range 并集。
- [x] 4. 在 `ScriptLoader.kt` 与 `DualWorldScriptLoader.kt` 的 `initDefaultJsParameters()` 增加 `TEXT_NODE_RECT` 默认值，并将 `putAll` 改为 `getOrPut` 语义，避免覆盖调用方提前设置的值。
- [x] 5. 扩充 `src/test/js/dom_rect.test.js`：mock `document.createRange`，覆盖多矩形并集、滚动偏移、全零矩形、纯空白、异常降级和非文本节点。
- [x] 6. 扩充 `src/test/js/feature_calculator.test.js`：断言默认模式 `textNodeRects` 等于父框；`range` 模式取自定义并集且与 `vi` 不同；无矩形时省略 `tvN`。
- [x] 7. 扩充 `DualWorldScriptLoaderTest.kt`：断言 isolated world 脚本包含默认值，`addInitParameter(..., "range")` 可覆盖，并在用例结束时恢复默认值。
- [x] 8. 新增 E2E 文本矩形用例：覆盖多行段落、表格单元格、行内 `span`、`display:none`、`display:contents`、`iframe` 子树，并与页面内 Range 并集对比。
- [x] 9. 运行验证：`./mvnw test -pl pulsar-core/pulsar-browser -DrunJsTests=true`，以及相关 E2E 用例；修复发现的问题。
- [x] 10. 完成独立审查，按意见修复后复审通过。
- [x] 11. 补充注入 JS 专项测试：两个 loader 生成的脚本包含 `getTextNodeDocumentRect`/`storeTextNodeRect` 与默认配置；E2E 断言 isolated world 暴露该 API 且直接测量结果与 Range 并集一致；JS 单测覆盖文本节点与元素兄弟交错时的 `tvN` 索引对齐。