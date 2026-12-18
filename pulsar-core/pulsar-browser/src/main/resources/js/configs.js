const __pulsar_DEFAULT_CONFIGS = {
    "propertyNames": ['font-size', 'color', 'background-color'],
    "viewPortWidth": 1920,
    "viewPortHeight": 1080,
    "META_INFORMATION_ID": "PulsarMetaInformation",
    "SCRIPT_SECTION_ID": "PulsarScriptSection",
    "ATTR_HIDDEN": "_h",
    "ATTR_OVERFLOW_HIDDEN": "_oh",
    "ATTR_OVERFLOW_VISIBLE": "_visible",
    "ATTR_ELEMENT_NODE_VI": "vi",
    "ATTR_TEXT_NODE_VI": "tv",
    // Number of text-node boxes dropped by the tvN budget on an element, if any
    "ATTR_TEXT_NODE_VI_TRUNCATED": "tvt",
    "ATTR_COMPUTED_STYLE": null,
    "ATTR_ELEMENT_NODE_DATA": null,
    "VI_COMPRESSION": "none",
    // How a text node's `tvN` box is measured:
    // - "parent" (default): the parent element's rect, byte-compatible with older captures
    // - "range": the union of the text node's own Range line boxes, in document coordinates
    "TEXT_NODE_RECT": "parent",
    // Anti-explosion budget for tvN: max boxes per element (0 = unlimited),
    // max boxes per document (0 = unlimited), and whether collapsible
    // whitespace-only text nodes are skipped before budgeting.
    // Unlimited by default so every text element gets its box saved; set a
    // positive cap to opt into truncation (recorded as tvt="N").
    "TEXT_NODE_RECT_MAX_PER_ELEMENT": 0,
    "TEXT_NODE_RECT_MAX_TOTAL": 0,
    "TEXT_NODE_RECT_SKIP_WHITESPACE": true
};
