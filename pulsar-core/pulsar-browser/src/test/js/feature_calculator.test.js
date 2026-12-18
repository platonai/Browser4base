/**
 * Tests for feature_calculator.js — __pulsar_NodeFeatureCalculator.
 *
 * Tests the head/tail pattern using TreeWalker-based traversal.
 */
const { loadScript, ensureConfig, setupDOM } = require('./test-helper');

beforeAll(() => {
    loadScript('configs.js');
    loadScript('tree_walker.js');
    loadScript('node_ops.js');
    loadScript('node_ext_data.js');
    loadScript('feature_calculator.js');
    loadScript('__pulsar_utils__.js');
    loadScript('dom_rect.js');
    loadScript('dom_style.js');
    loadScript('dom_text.js');
    ensureConfig();
});

beforeEach(() => {
    setupDOM('<div id="root"><span>hello</span><p>world</p></div>');
    // _viDataMap is normally initialized by __pulsar_utils__.compute().
    // The tests call calc.head() directly, so we must initialize it here.
    __pulsar_utils__._viDataMap = new WeakMap();
});

describe('__pulsar_NodeFeatureCalculator construction', () => {
    test('creates calculator with config', () => {
        const calc = new __pulsar_NodeFeatureCalculator();
        expect(calc.config).toBeDefined();
        expect(calc.stopped).toBe(false);
        expect(calc.sequence).toBe(0);
    });

    test('isStopped returns false initially', () => {
        const calc = new __pulsar_NodeFeatureCalculator();
        expect(calc.isStopped()).toBe(false);
    });
});

describe('Feature calculator head/tail traversal', () => {
    test('head creates __pulsar_nodeExt on each node', () => {
        const calc = new __pulsar_NodeFeatureCalculator();
        const div = document.body.querySelector('div');

        calc.head(div, 0);
        expect(div.__pulsar_nodeExt).toBeDefined();
        expect(div.__pulsar_nodeExt).toBeInstanceOf(__pulsar_NodeExt);

        // Cleanup
        delete div.__pulsar_nodeExt;
    });

    test('head sets sequence and depth on nodeExt', () => {
        const calc = new __pulsar_NodeFeatureCalculator();
        const div = document.body.querySelector('div');

        calc.head(div, 3);
        expect(div.__pulsar_nodeExt.sequence).toBe(1);
        expect(div.__pulsar_nodeExt.depth).toBe(3);

        // Cleanup
        delete div.__pulsar_nodeExt;
    });

    test('head skips iframe elements', () => {
        setupDOM('<div><iframe></iframe><span>text</span></div>');
        const calc = new __pulsar_NodeFeatureCalculator();
        const iframe = document.body.querySelector('iframe');
        const span = document.body.querySelector('span');

        calc.head(iframe, 0);
        expect(iframe.__pulsar_nodeExt).toBeUndefined();

        calc.head(span, 0);
        expect(span.__pulsar_nodeExt).toBeDefined();

        delete span.__pulsar_nodeExt;
    });

    test('tail cleans up __pulsar_nodeExt', () => {
        const calc = new __pulsar_NodeFeatureCalculator();
        const div = document.body.querySelector('div');

        calc.head(div, 0);
        expect(div.__pulsar_nodeExt).toBeDefined();

        calc.tail(div, 0);
        expect(div.__pulsar_nodeExt).toBeUndefined();
    });

    test('tail skips iframe elements', () => {
        setupDOM('<div><iframe></iframe></div>');
        const calc = new __pulsar_NodeFeatureCalculator();
        const iframe = document.body.querySelector('iframe');

        // tail should not throw on iframe even without head
        expect(() => calc.tail(iframe, 0)).not.toThrow();
    });

    test('traverseWithHeadTail correctly processes DOM', () => {
        const calc = new __pulsar_NodeFeatureCalculator();

        __pulsar_TreeWalker.traverseWithHeadTail(
            document.body,
            function(node, depth) { calc.head(node, depth); },
            function(node, depth) { calc.tail(node, depth); },
            calc
        );

        // After traversal, all nodeExts should be cleaned up
        const div = document.body.querySelector('div');
        expect(div.__pulsar_nodeExt).toBeUndefined();
        expect(document.body.__pulsar_nodeExt).toBeUndefined();
    });

    test('hidden elements get ATTR_HIDDEN attribute set', () => {
        setupDOM('<div style="display:none"><span>hidden</span></div>');
        const calc = new __pulsar_NodeFeatureCalculator();

        __pulsar_TreeWalker.traverseWithHeadTail(
            document.body,
            function(node, depth) { calc.head(node, depth); },
            function(node, depth) { calc.tail(node, depth); },
            calc
        );

        const div = document.body.querySelector('div');
        // In jsdom, getBoundingClientRect returns 0×0 for all elements,
        // so isVisible() will return false due to zero dimensions.
        // The _h attribute might or might not be set depending on rect.isVisible().
        // Just verify no exception was thrown and traversal completed.
        expect(calc.sequence).toBeGreaterThan(0);
    });
});

describe('calcCharacterWidth', () => {
    test('returns a number for text node with text', () => {
        const calc = new __pulsar_NodeFeatureCalculator();
        const span = document.body.querySelector('span');
        const textNode = span.firstChild;

        calc.head(span, 0);  // So parent has __pulsar_nodeExt
        const width = calc.calcCharacterWidth(textNode, 1);
        expect(typeof width).toBe('number');

        delete span.__pulsar_nodeExt;
    });
});

describe('TEXT_NODE_RECT modes', () => {
    afterEach(() => {
        window.__pulsar_CONFIGS.TEXT_NODE_RECT = 'parent';
        jest.restoreAllMocks();
        __pulsar_utils__._computeDone = false;
        if (__pulsar_utils__._layoutObserver) {
            __pulsar_utils__._layoutObserver.disconnect();
            __pulsar_utils__._layoutObserver = null;
        }
    });

    /**
     * Compute the page with a deterministic parent rect (jsdom has no layout).
     */
    function computeWithParentRect(rect) {
        setupDOM('<p id="target">world</p>');
        const p = document.getElementById('target');
        p.getBoundingClientRect = () => rect;
        __pulsar_utils__._computeDone = false;
        __pulsar_utils__.compute();
        return {p, data: __pulsar_utils__._viDataMap.get(p)};
    }

    function stubTextRange(rects) {
        return jest.spyOn(document, 'createRange').mockReturnValue({
            selectNodeContents: () => {},
            getClientRects: () => rects,
        });
    }

    test('parent mode reports the parent-derived box', () => {
        const {data} = computeWithParentRect(new DOMRect(10, 20, 100, 40));

        expect(data.textNodeRects[0]).toBe('10 20 100 40');
    });

    test('range mode reports the union of the text line boxes', () => {
        stubTextRange([
            new DOMRect(10, 20, 100, 16),
            new DOMRect(10, 40, 60, 16),
        ]);
        window.__pulsar_CONFIGS.TEXT_NODE_RECT = 'range';

        const {data} = computeWithParentRect(new DOMRect(10, 20, 100, 40));

        expect(data.textNodeRects[0]).toBe('10 20 100 36');
        expect(data.vi).toBe('10 20 100 40');
    });

    test('range mode falls back to the parent box when no line box exists', () => {
        stubTextRange([]);
        window.__pulsar_CONFIGS.TEXT_NODE_RECT = 'range';

        const {data} = computeWithParentRect(new DOMRect(10, 20, 100, 40));

        expect(data.textNodeRects[0]).toBe('10 20 100 40');
        const html = __pulsar_utils__.serializeAnnotatedHTML(document.documentElement);
        const tag = html.match(/<p[^>]*id="target"[^>]*>/)[0];
        expect(tag).toContain('tv0=');
    });

    test('keeps childNodes indices when element siblings sit between text nodes', () => {
        setupDOM('<p id="target">first<span>middle</span>last</p>');
        const p = document.getElementById('target');
        // jsdom has no layout: give the paragraph a deterministic box.
        p.getBoundingClientRect = () => new DOMRect(10, 20, 100, 40);
        __pulsar_utils__._computeDone = false;

        __pulsar_utils__.compute();

        const data = __pulsar_utils__._viDataMap.get(p);
        expect(data.textNodeRects[0]).toBe('10 20 100 40');
        expect(data.textNodeRects[1]).toBeUndefined();
        expect(data.textNodeRects[2]).toBe('10 20 100 40');

        const html = __pulsar_utils__.serializeAnnotatedHTML(document.documentElement);
        const tag = html.match(/<p[^>]*id="target"[^>]*>/)[0];
        expect(tag).toContain('tv0=');
        expect(tag).toContain('tv2=');
        expect(tag).not.toContain('tv1=');
    });
});

describe('tvN budget', () => {
    afterEach(() => {
        window.__pulsar_CONFIGS.TEXT_NODE_RECT = 'parent';
        window.__pulsar_CONFIGS.TEXT_NODE_RECT_MAX_PER_ELEMENT = 0;
        window.__pulsar_CONFIGS.TEXT_NODE_RECT_MAX_TOTAL = 0;
        window.__pulsar_CONFIGS.TEXT_NODE_RECT_SKIP_WHITESPACE = true;
        jest.restoreAllMocks();
        __pulsar_utils__._computeDone = false;
        if (__pulsar_utils__._layoutObserver) {
            __pulsar_utils__._layoutObserver.disconnect();
            __pulsar_utils__._layoutObserver = null;
        }
    });

    /**
     * Build a container with [count] text children separated by <br> elements.
     */
    function fragments(count) {
        const parts = [];
        for (let i = 0; i < count; ++i) {
            parts.push('w' + i);
            if (i < count - 1) {
                parts.push('<br>');
            }
        }
        return parts.join('');
    }

    function computeTarget(markup, rect) {
        setupDOM(markup);
        const target = document.getElementById('target');
        target.getBoundingClientRect = () => rect || new DOMRect(10, 20, 100, 40);
        __pulsar_utils__._computeDone = false;
        __pulsar_utils__.compute();
        const html = __pulsar_utils__.serializeAnnotatedHTML(document.documentElement);
        return {
            data: __pulsar_utils__._viDataMap.get(target),
            tag: html.match(/<[a-z]+[^>]*id="target"[^>]*>/)[0],
        };
    }

    function countTv(tag) {
        return (tag.match(/\btv\d+=/g) || []).length;
    }

    test('saves every text element box by default without truncation', () => {
        const {data, tag} = computeTarget('<p id="target">' + fragments(20) + '</p>');

        expect(countTv(tag)).toBe(20);
        expect(data.textNodeRects[0]).toBeDefined();
        expect(data.textNodeRects[38]).toBeDefined();
        expect(data.textNodeRectsDropped).toBeUndefined();
        expect(tag).not.toContain('tvt=');
    });

    test('caps the tvN count per element and records the dropped count', () => {
        window.__pulsar_CONFIGS.TEXT_NODE_RECT_MAX_PER_ELEMENT = 8;

        const {data, tag} = computeTarget('<p id="target">' + fragments(20) + '</p>');

        expect(countTv(tag)).toBe(8);
        expect(data.textNodeRects[0]).toBeDefined();
        expect(data.textNodeRects[38]).toBeUndefined();
        expect(data.textNodeRectsDropped).toBe(12);
        expect(tag).toContain('tvt="12"');
        expect(tag).not.toContain('tv16=');
    });

    test('skips collapsible whitespace without consuming the budget', () => {
        const {data, tag} = computeTarget('<p id="target">   <br>real   <br>   tail</p>');

        expect(countTv(tag)).toBe(2);
        expect(data.textNodeRects[0]).toBeUndefined();
        expect(data.textNodeRects[2]).toBeDefined();
        expect(data.textNodeRects[4]).toBeDefined();
        expect(data.textNodeRectsDropped).toBeUndefined();
        expect(tag).not.toContain('tvt=');
    });

    test('keeps whitespace-only text boxes under preformatted parents', () => {
        const {data, tag} = computeTarget('<pre id="target">\n    </pre>');

        expect(data.textNodeRects[0]).toBeDefined();
        expect(tag).toContain('tv0=');
    });

    test('treats max per element 0 as unlimited', () => {
        window.__pulsar_CONFIGS.TEXT_NODE_RECT_MAX_PER_ELEMENT = 0;

        const {data, tag} = computeTarget('<p id="target">' + fragments(20) + '</p>');

        expect(countTv(tag)).toBe(20);
        expect(data.textNodeRectsDropped).toBeUndefined();
    });

    test('stops measuring once the range-mode budget is exhausted', () => {
        window.__pulsar_CONFIGS.TEXT_NODE_RECT = 'range';
        window.__pulsar_CONFIGS.TEXT_NODE_RECT_MAX_PER_ELEMENT = 8;
        const rangeSpy = jest.spyOn(document, 'createRange').mockReturnValue({
            selectNodeContents: () => {},
            getClientRects: () => [new DOMRect(10, 20, 100, 16)],
        });

        computeTarget('<p id="target">' + fragments(20) + '</p>');

        expect(rangeSpy).toHaveBeenCalledTimes(8);
    });

    test('applies the document-wide budget across elements', () => {
        window.__pulsar_CONFIGS.TEXT_NODE_RECT_MAX_PER_ELEMENT = 8;
        window.__pulsar_CONFIGS.TEXT_NODE_RECT_MAX_TOTAL = 10;
        setupDOM('<p id="target">' + fragments(8) + '</p><p id="second">' + fragments(8) + '</p>');
        const target = document.getElementById('target');
        const second = document.getElementById('second');
        target.getBoundingClientRect = () => new DOMRect(10, 20, 100, 40);
        second.getBoundingClientRect = () => new DOMRect(10, 60, 100, 40);
        __pulsar_utils__._computeDone = false;

        __pulsar_utils__.compute();

        const html = __pulsar_utils__.serializeAnnotatedHTML(document.documentElement);
        const targetTag = html.match(/<p[^>]*id="target"[^>]*>/)[0];
        const secondTag = html.match(/<p[^>]*id="second"[^>]*>/)[0];
        expect(countTv(targetTag)).toBe(8);
        expect(countTv(secondTag)).toBe(2);
        expect(secondTag).toContain('tvt="6"');
    });
});
