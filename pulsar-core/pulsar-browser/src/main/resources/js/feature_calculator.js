/**
 * Created by Vincent on 16-5-17.
 *
 * NodeVisitor: used with NodeTraversor together
 */

/**
 * Merge computed visual-information properties into the WeakMap entry for a node.
 * Used by NodeFeatureCalculator to store vi, _h, _oh, tvN, etc. without mutating
 * the live DOM.  The serializer later reads this map to inject attributes into
 * the captured HTML.
 *
 * @param node {Element} the DOM element
 * @param props {Object} properties to merge (vi, hidden, overflowHidden, textNodeRects, charWidth, elementData)
 */
function _storeViData(node, props) {
    if (!node || node.nodeType !== Node.ELEMENT_NODE) return;
    var map = __pulsar_utils__._viDataMap;
    var existing = map.get(node) || {};
    // Shallow merge is sufficient: each property is independently set by
    // calcSelfIndicator / tail / calcCharacterWidth and never overlapping.
    for (var key in props) {
        if (props.hasOwnProperty(key)) {
            existing[key] = props[key];
        }
    }
    map.set(node, existing);
}

/**
 * Check if a parent element has overflow-hidden, first consulting the WeakMap
 * (where _storeViData records it) and falling back to a DOM attribute check
 * for backward compatibility.
 *
 * @param parentNode {Element} the parent element
 * @param config {Object} the config with ATTR_OVERFLOW_HIDDEN
 * @return {boolean}
 */
function _isParentOverflowHidden(parentNode, config) {
    var viData = __pulsar_utils__._viDataMap.get(parentNode);
    if (viData && viData.overflowHidden) return true;
    return parentNode.hasAttribute(config.ATTR_OVERFLOW_HIDDEN);
}

/**
 * Read a non-negative integer tvN budget from the runtime config.
 *
 * @param value {*} configured value
 * @param defaultValue {Number} used when the value is absent or invalid
 * @return {Number} a non-negative integer, 0 meaning unlimited where applicable
 * */
function _readTextNodeRectBudget(value, defaultValue) {
    let budget = Number(value);
    return Number.isFinite(budget) && budget >= 0 ? Math.floor(budget) : defaultValue;
}

/**
 * Whether a parent element preserves whitespace, in which case whitespace-only
 * text nodes still carry layout and must not be skipped.
 *
 * @param parent {Element}
 * @return {Boolean}
 * */
function _preservesWhitespace(parent) {
    let parentExt = parent.__pulsar_nodeExt;
    let whiteSpace = parentExt && parentExt.styles ? parentExt.styles["white-space"] : null;
    if (!whiteSpace) {
        // Fallback for callers that reach a text node before the parent style
        // snapshot exists; never treat unknown whitespace as collapsible.
        whiteSpace = window.getComputedStyle(parent).getPropertyValue("white-space");
    }
    return whiteSpace === "pre" || whiteSpace === "pre-wrap"
        || whiteSpace === "pre-line" || whiteSpace === "break-spaces";
}

/**
 * Create a new NodeFeatureCalculator
 */
let __pulsar_NodeFeatureCalculator = function() {
    this.stopped = false;

    this.config = __pulsar_utils__.getConfig()

    this.debug = this.config.debug;

    this.sequence = 0;

    // tvN anti-explosion budget, scoped to one compute(): emitted boxes per
    // parent element and across the whole document.
    this._textNodeRectCounts = new WeakMap();
    this._textNodeRectTotal = 0;
};

/**
 * Check if stopped
 */
__pulsar_NodeFeatureCalculator.prototype.isStopped = function() {
    return this.stopped;
};

/**
 * Enter the element for the first time
 * @param node {Node} the node to enter
 * @param  depth {Number} the depth in the DOM
 */
__pulsar_NodeFeatureCalculator.prototype.head = function(node, depth) {
    // Previously we relied on Node.prototype injections. Now we use NodeOps / NodeExt.
    if (NodeOps.isIFrame(node)) {
        return
    }

    ++this.sequence;

    node.__pulsar_nodeExt = new __pulsar_NodeExt(node, this.config);

    this.calcSelfIndicator(node, depth);

    if (NodeOps.isText(node)) {
        // Budget is granted in document order (head pass); the box is measured
        // later in the reverse tail pass only when a slot was granted.
        node.__pulsar_tvGranted = this.grantTextNodeRect(node, this.config);
    }
};

/**
 * Calculate the features of the Node itself
 * @param node {Node|Text|HTMLElement} the node to enter
 * @param  depth {Number} the depth in the DOM
 */
__pulsar_NodeFeatureCalculator.prototype.calcSelfIndicator = function(node, depth) {
    let nodeExt = node.__pulsar_nodeExt;

    if (NodeOps.isText(node)) {
        this.calcCharacterWidth(node, depth);
    }

    nodeExt.depth = depth;
    nodeExt.sequence = this.sequence;

    if (NodeOps.isElement(node)) {
        // Browser computed styles. Only leaf elements matter
        nodeExt.propertyNames = this.config.propertyNames || [];
        let morePropertyNames = nodeExt.propertyNames.concat("overflow", "white-space");
        nodeExt.styles = __pulsar_utils__.getComputedStyle(node, morePropertyNames);
    }

    // Calculate the rectangle of this node
    nodeExt.rect = NodeOps.getRect(node);

    if (NodeOps.isElement(node)) {
        // "hidden" seems not defined properly,
        // In some cases, the parent element is "hidden", but the children are not expected to be hidden.
        // for example, ul tag often have a zero dimension.
        if (nodeExt.isHidden()) {
            // TODO: if there is already a `_h` attribute, use a longer one
            let attrName = this.config.ATTR_HIDDEN
            if (node.hasAttribute(attrName)) {
                attrName = "_ps_" + this.config.ATTR_HIDDEN
            }
            _storeViData(node, {hidden: {attrName: attrName}});
        }

        if (nodeExt.isOverflowHidden() || (nodeExt.hasParent() && _isParentOverflowHidden(nodeExt.parent().node, this.config))) {
            _storeViData(node, {overflowHidden: true});
        }
    }

    // all descendant nodes should be smaller than this one
    if (nodeExt.hasOverflowHidden()) {
        // TODO: also update max height
        nodeExt.updateMaxWidth(nodeExt.rect ? nodeExt.rect.width : 0);
    } else {
        nodeExt.updateMaxWidth(window.innerWidth || this.config.viewPortWidth);
    }

    nodeExt.adjustDOMRect();
};

/**
 * Leaving the element
 *
 * @param node {Node|Element} the node visited
 * @param  depth {Number} the depth in the DOM
 */
__pulsar_NodeFeatureCalculator.prototype.tail = function(node, depth) {
    if (NodeOps.isIFrame(node)) {
        return
    }

    let config = this.config
    let nodeExt = node.__pulsar_nodeExt;
    if (!nodeExt) {
        return
    }

    if (NodeOps.isText(node)) {
        if (node.__pulsar_tvGranted) {
            this.storeTextNodeRect(node, nodeExt, config);
        }
        delete node.__pulsar_tvGranted;
    } else if (NodeOps.isElement(node)) {
        var viProps = {};

        if (config.ATTR_ELEMENT_NODE_DATA) {
            let data = nodeExt.formatDOMRect() + "|" + nodeExt.sequence + "|" + nodeExt.formatStyles()
            viProps.elementData = data;
        }

        viProps.vi = nodeExt.formatDOMRect();

        _storeViData(node, viProps);
    }

    if (this.debug > 0) {
        this.addDebugInfo(node)
    }

    delete node.__pulsar_nodeExt
};

/**
 * Record a text node's `tvN` box on its parent element.
 *
 * tail() visits children before parents, so the parent cannot read a child's
 * `__pulsar_nodeExt` (it is deleted when the child's own tail runs).  Writing
 * the box to the parent's WeakMap entry here keeps the `tvN` payload and lets
 * `TEXT_NODE_RECT` choose the measurement source:
 *
 * - "parent" (default): the parent-derived rect, as in 4.11.x
 * - "range": the union of the text node's own line boxes in document space
 *
 * @param node {Node|Text} the text node being left
 * @param nodeExt {__pulsar_NodeExt} its feature data
 * @param config {Object} the runtime config
 * */
/**
 * Decide whether a text node may contribute a `tvN` box, in document order.
 *
 * Collapsible whitespace is skipped before budgeting so indentation cannot
 * consume the budget.  When a per-element or document-wide cap is reached the
 * drop is counted on the parent, and the box is never measured.
 *
 * @param node {Text} the text node being entered
 * @param config {Object} the runtime config
 * @return {Boolean} true when the node may be measured and stored
 * */
__pulsar_NodeFeatureCalculator.prototype.grantTextNodeRect = function(node, config) {
    let parent = node.parentElement;
    if (!parent) {
        return false;
    }

    // Non-HTML elements are serialized through outerHTML and never carry tvN.
    if (parent.namespaceURI && parent.namespaceURI !== "http://www.w3.org/1999/xhtml") {
        return false;
    }

    // Collapsible whitespace would only repeat the parent box: skip it before it
    // can consume the budget.  Preformatted whitespace still has layout.
    if (config.TEXT_NODE_RECT_SKIP_WHITESPACE !== false
            && __pulsar_utils__.getTextContent(node).length === 0
            && !_preservesWhitespace(parent)) {
        return false;
    }

    let maxPerElement = _readTextNodeRectBudget(config.TEXT_NODE_RECT_MAX_PER_ELEMENT, 0);
    let maxTotal = _readTextNodeRectBudget(config.TEXT_NODE_RECT_MAX_TOTAL, 0);

    let counts = this._textNodeRectCounts;
    let budget = counts.get(parent);
    if (!budget) {
        budget = {count: 0};
        counts.set(parent, budget);
    }

    if ((maxPerElement > 0 && budget.count >= maxPerElement)
            || (maxTotal > 0 && this._textNodeRectTotal >= maxTotal)) {
        this.recordDroppedTextNodeRect(parent);
        return false;
    }

    ++budget.count;
    ++this._textNodeRectTotal;
    return true;
};

/**
 * Record a granted text node's `tvN` box on its parent element.
 *
 * tail() visits children before parents, so the parent cannot read a child's
 * `__pulsar_nodeExt` (it is deleted when the child's own tail runs).  Writing
 * the box to the parent's WeakMap entry here keeps the `tvN` payload and lets
 * `TEXT_NODE_RECT` choose the measurement source:
 *
 * - "parent" (default): the parent-derived rect, as in 4.11.x
 * - "range": the union of the text node's own line boxes in document space
 *
 * @param node {Node|Text} the text node being left
 * @param nodeExt {__pulsar_NodeExt} its feature data
 * @param config {Object} the runtime config
 * */
__pulsar_NodeFeatureCalculator.prototype.storeTextNodeRect = function(node, nodeExt, config) {
    let parent = node.parentElement;
    if (!parent) {
        return;
    }

    let rect = nodeExt.rect;
    if ((config.TEXT_NODE_RECT || "parent") === "range") {
        let rangeRect = __pulsar_utils__.getTextNodeDocumentRect(node);
        if (rangeRect) {
            rect = rangeRect;
        }
    }

    // 'tv' is short for 'text node vision information'
    let tv = __pulsar_utils__.formatDOMRect(rect);
    if (!tv) {
        return;
    }

    let index = Array.prototype.indexOf.call(parent.childNodes, node);
    if (index < 0) {
        return;
    }

    let parentViData = __pulsar_utils__._viDataMap.get(parent) || {};
    // Each text child contributes one entry; keep the siblings already recorded.
    let rects = parentViData.textNodeRects ? parentViData.textNodeRects.slice() : [];
    rects[index] = tv;
    _storeViData(parent, {textNodeRects: rects});
};

/**
 * Record that one text-node box of the parent was dropped by the tvN budget, so
 * consumers can tell missing boxes from zero-size ones.
 *
 * @param parent {Element} the parent element
 * */
__pulsar_NodeFeatureCalculator.prototype.recordDroppedTextNodeRect = function(parent) {
    let parentViData = __pulsar_utils__._viDataMap.get(parent) || {};
    let dropped = (parentViData.textNodeRectsDropped || 0) + 1;
    _storeViData(parent, {textNodeRectsDropped: dropped});
};

/**
 * Calculate the width of the text node, this is a complement of the rectangle information, can be used for debugging
 *
 * @param node {Node} the node to enter
 * @param  depth {Number} the depth in the DOM
 * @return {Number}
 */
__pulsar_NodeFeatureCalculator.prototype.calcCharacterWidth = function(node, depth) {
    let parent = node.parentElement;
    // Read char-width from the WeakMap (no DOM pollution)
    var parentViData = __pulsar_utils__._viDataMap.get(parent);
    let cw = parentViData ? parentViData.charWidth : null;
    let width = 0;
    if (!cw) {
        let text = __pulsar_utils__.getTextContent(node);
        if (text.length > 0) {
            width = __pulsar_utils__.getElementTextWidth(text, parent);
            cw = Math.round(width / text.length * 10) / 10;
            _storeViData(parent, {charWidth: cw.toString()});
        }
    }
    return width
};

__pulsar_NodeFeatureCalculator.prototype.addDebugInfo = function(node) {
    if (!node.__pulsar_nodeExt) {
        return
    }

    let config = this.config;
    let nodeExt = node.__pulsar_nodeExt;

    if (NodeOps.isText(node)) {
        // 'tl' is short for 'text length', it's used to diagnosis
        if (node.textContent) {
            __pulsar_utils__.addTuple(node, config.ATTR_DEBUG, "tl" + nodeExt.sequence, node.textContent.length);
        }
    } else {
        let descend = __pulsar_utils__.getIntAttribute(node, "_d", 0);
        __pulsar_utils__.increaseIntAttribute(node.parentElement, '_d', 1);
    }
};
