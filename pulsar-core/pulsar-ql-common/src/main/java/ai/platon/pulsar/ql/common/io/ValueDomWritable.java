package ai.platon.pulsar.ql.common.io;

import ai.platon.pulsar.common.concurrent.ConcurrentLRUCache;
import ai.platon.pulsar.common.io.Writable;
import ai.platon.pulsar.dom.Documents;
import ai.platon.pulsar.dom.FeaturedDocument;
import ai.platon.pulsar.ql.common.types.ValueDom;
import org.h2.api.ErrorCode;
import org.h2.message.DbException;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;

public class ValueDomWritable implements Writable {

    public static int CACHE_SIZE = 200;
    private static final Duration CACHE_EXPIRES = Duration.ofMinutes(10);
    private static final Duration CLIENT_CACHE_EXPIRES = Duration.ofMinutes(30);
    private static final String ROOT_SELECTOR = "#root";

    // server side: document id (baseUri + content hash) -> html
    private static final ConcurrentLRUCache<String, String> pageCache =
            new ConcurrentLRUCache<>(CACHE_EXPIRES, CACHE_SIZE);

    // client side: document id -> parsed document
    private static final ConcurrentLRUCache<String, FeaturedDocument> documentCache =
            new ConcurrentLRUCache<>(CLIENT_CACHE_EXPIRES, CACHE_SIZE);

    private ValueDom dom;

    public ValueDomWritable() {
    }

    public ValueDomWritable(ValueDom dom) {
        this.dom = dom;
    }

    public ValueDom get() {
        return dom;
    }

    @Override
    public void write(DataOutput out) throws IOException {
        Element ele = dom.getElement();
        Document doc = ele.ownerDocument();
        String baseUri = doc.baseUri();
        // The document root has the fixed selector "#root" since jsoup does not
        // build a path selector for the document itself.
        String selector = ele instanceof Document ? ROOT_SELECTOR : ele.cssSelector();
        String html = outerHtml(doc);
        String documentId = documentId(baseUri, html);

        writeString(out, baseUri);
        writeString(out, selector);
        writeString(out, documentId);

        if (pageCache.get(documentId) != null) {
            // tell the client the document is already cached
            out.writeBoolean(true);
        } else {
            pageCache.put(documentId, html);
            out.writeBoolean(false);
            byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
            out.writeInt(bytes.length);
            out.write(bytes);
        }
    }

    /**
     * A cached payload requires the client to already hold the referenced document.
     * If the document is missing (for example after a restart, cache eviction or a fresh client),
     * deserialization fails fast instead of silently degrading to a nil dom.
     * */
    @Override
    public void readFields(DataInput in) throws IOException {
        String baseUri = readString(in);
        String selector = readString(in);
        String documentId = readString(in);
        boolean cached = in.readBoolean();

        FeaturedDocument doc;
        if (cached) {
            doc = documentCache.get(documentId);
            if (doc == null) {
                throw DbException.get(ErrorCode.DESERIALIZATION_FAILED_1,
                        "Cached document is missing on the client: baseUri=" + baseUri
                                + ", documentId=" + documentId);
            }
        } else {
            int htmlLength = in.readInt();
            if (htmlLength < 0) {
                throw new IOException("Invalid html length: " + htmlLength);
            }
            byte[] bytes = new byte[htmlLength];
            in.readFully(bytes);
            String html = new String(bytes, StandardCharsets.UTF_8);

            doc = Documents.INSTANCE.parse(html, baseUri);
            documentCache.put(documentId, doc);
        }

        dom = resolve(doc, selector);
    }

    /**
     * Read the legacy (format version 1) layout: baseUri line, selector line, int html length, html bytes.
     * */
    public void readLegacyFields(DataInput in) throws IOException {
        String baseUri = in.readLine();
        String selector = in.readLine();
        int htmlLength = in.readInt();
        if (baseUri == null || selector == null || htmlLength < 0) {
            throw new IOException("Invalid legacy ValueDom payload");
        }

        byte[] bytes = new byte[htmlLength];
        in.readFully(bytes);
        String html = new String(bytes, StandardCharsets.UTF_8);

        FeaturedDocument doc = Documents.INSTANCE.parse(html, baseUri);
        dom = resolve(doc, selector);
    }

    private static ValueDom resolve(FeaturedDocument doc, String selector) {
        Element ele;
        if (selector.isEmpty() || ROOT_SELECTOR.equals(selector)) {
            ele = doc.unbox();
        } else {
            // selectFirst throws NoSuchElementException when the selector does not match
            ele = doc.selectFirstOrNull(selector);
        }
        return ValueDom.getOrNil(ele);
    }

    /**
     * Serialize the document with pretty print disabled to keep the node structure (and therefore
     * node sequence based identities) identical after a round trip.
     * */
    private static String outerHtml(Document doc) {
        synchronized (doc) {
            boolean prettyPrint = doc.outputSettings().prettyPrint();
            if (!prettyPrint) {
                return doc.outerHtml();
            }
            doc.outputSettings().prettyPrint(false);
            try {
                return doc.outerHtml();
            } finally {
                doc.outputSettings().prettyPrint(true);
            }
        }
    }

    private static String documentId(String baseUri, String html) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(baseUri.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update(html.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    private static void writeString(DataOutput out, String value) throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    private static String readString(DataInput in) throws IOException {
        int length = in.readInt();
        if (length < 0) {
            throw new IOException("Invalid string length: " + length);
        }
        byte[] bytes = new byte[length];
        in.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }
}
