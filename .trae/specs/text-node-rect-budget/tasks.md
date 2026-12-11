# tvN 配额防护任务

- [x] 1. 在 `configs.js` 增加 `ATTR_TEXT_NODE_VI_TRUNCATED: "tvt"`、`TEXT_NODE_RECT_MAX_PER_ELEMENT: 8`、`TEXT_NODE_RECT_MAX_TOTAL: 0`、`TEXT_NODE_RECT_SKIP_WHITESPACE: true`。
- [x] 2. 在 `AppConstants.java` 增加 `PULSAR_ATTR_TEXT_NODE_VI_TRUNCATED`，并在 `ScriptLoader.kt`、`DualWorldScriptLoader.kt` 的 `initDefaultJsParameters()` 注入新默认值。
- [x] 3. 在 `feature_calculator.js` 增加预算读取、空白保留判定与 calculator 级计数器。
- [x] 4. 在 `head()` 中以文档顺序调用 `grantTextNodeRect()` 授予配额，超限时记录父元素丢弃数量；`tail()` 只测量已授权的文本节点。
- [x] 5. 在序列化器中输出 `tvt="N"`，仅在存在丢弃时输出。
- [x] 6. 更新 `test-helper.js` 两处默认配置。
- [x] 7. 扩充 JS 单元测试：每元素上限与 `tvt`、空白跳过、`pre` 保留、`0` 不限制、`range` 短路、文档总量上限。
- [x] 8. 扩充 `ScriptLoaderTest.kt`、`DualWorldScriptLoaderTest.kt`，断言新默认值出现在生成脚本中。
- [x] 9. 新增 E2E 配额用例：20 个文本片段输出 8 条 + `tvt="12"`，空白夹具只输出真实文本。
- [x] 10. 运行 JS/loader/E2E 验证并修复问题。
- [x] 11. 完成独立审查，按意见修复后复审通过。