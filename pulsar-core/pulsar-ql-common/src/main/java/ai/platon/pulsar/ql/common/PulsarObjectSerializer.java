package ai.platon.pulsar.ql.common;

import ai.platon.pulsar.ql.common.io.ValueDomWritable;
import ai.platon.pulsar.ql.common.types.ValueDom;
import ai.platon.pulsar.ql.common.types.ValueStringJSON;
import ai.platon.pulsar.ql.common.types.ValueURI;
import org.h2.api.ErrorCode;
import org.h2.api.JavaObjectSerializer;
import org.h2.message.DbException;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * H2 {@link JavaObjectSerializer} for Pulsar custom value types.
 *
 * <p>Payload layout (all integers are big-endian):
 * <pre>
 * int type     // custom H2 data type id, e.g. ValueDom.type
 * int version  // FORMAT_VERSION
 * ... payload ...
 * </pre>
 * <ul>
 *     <li>ValueDom payload: UTF-8 strings baseUri, selector, documentId, a boolean cached flag and,
 *     when not cached, int htmlLength followed by UTF-8 html bytes.</li>
 *     <li>ValueStringJSON payload: UTF-8 jsonText and UTF-8 targetClassName.</li>
 *     <li>ValueURI payload: UTF-8 uri.</li>
 * </ul>
 *
 * <p>Payloads written by legacy format version 1 (without a version header) are still readable
 * by {@link #deserialize(byte[])} for ValueDom and ValueStringJSON.
 * */
public class PulsarObjectSerializer implements JavaObjectSerializer {

    /**
     * Version of the serialized payload layout. Bump it whenever the wire format changes.
     * */
    static final int FORMAT_VERSION = 2;

    @Override
    public byte[] serialize(Object obj) throws Exception {
        if (obj instanceof org.jsoup.nodes.Element ele) {
            obj = ValueDom.get(ele);
        }

        if (obj instanceof ValueDom dom) {
            try (ByteArrayOutputStream baos = new ByteArrayOutputStream(1024);
                 DataOutputStream out = new DataOutputStream(baos)) {
                out.writeInt(ValueDom.type);
                out.writeInt(FORMAT_VERSION);
                new ValueDomWritable(dom).write(out);
                out.flush();
                return baos.toByteArray();
            }
        }

        if (obj instanceof ValueStringJSON json) {
            String jsonText = json.getString();
            if (jsonText == null) {
                throw DbException.get(ErrorCode.SERIALIZATION_FAILED_1,
                        "ValueStringJSON content is null");
            }
            try (ByteArrayOutputStream baos = new ByteArrayOutputStream(1024);
                 DataOutputStream out = new DataOutputStream(baos)) {
                out.writeInt(ValueStringJSON.type);
                out.writeInt(FORMAT_VERSION);
                writeString(out, jsonText);
                writeString(out, json.getTargetClassName());
                out.flush();
                return baos.toByteArray();
            }
        }

        if (obj instanceof ValueURI uri) {
            if (uri.getURI() == null) {
                throw DbException.get(ErrorCode.SERIALIZATION_FAILED_1,
                        "ValueURI content is null");
            }
            try (ByteArrayOutputStream baos = new ByteArrayOutputStream(1024);
                 DataOutputStream out = new DataOutputStream(baos)) {
                out.writeInt(ValueURI.type);
                out.writeInt(FORMAT_VERSION);
                writeString(out, uri.getString());
                out.flush();
                return baos.toByteArray();
            }
        }

        String typeName = obj == null ? "null" : obj.getClass().getName();
        throw DbException.get(ErrorCode.SERIALIZATION_FAILED_1,
                "Unsupported object type: " + typeName);
    }

    @Override
    public Object deserialize(byte[] bytes) throws Exception {
        if (bytes == null) {
            throw DbException.get(ErrorCode.DESERIALIZATION_FAILED_1, "Serialized bytes are null");
        }

        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            int type = in.readInt();

            if (type != ValueDom.type && type != ValueStringJSON.type && type != ValueURI.type) {
                throw DbException.get(ErrorCode.DESERIALIZATION_FAILED_1,
                        "Unknown custom type #" + type);
            }

            int version = in.readInt();
            if (version == FORMAT_VERSION) {
                return deserializeCurrent(in, type);
            }

            Object legacy = tryDeserializeLegacy(bytes, type);
            if (legacy != null) {
                return legacy;
            }

            throw DbException.get(ErrorCode.DESERIALIZATION_FAILED_1,
                    "Unsupported serializer format version: " + version);
        }
    }

    private Object deserializeCurrent(DataInputStream in, int type) throws IOException {
        if (type == ValueDom.type) {
            ValueDomWritable writable = new ValueDomWritable();
            writable.readFields(in);
            return writable.get();
        }

        if (type == ValueStringJSON.type) {
            String jsonText = readString(in);
            String className = readString(in);
            return ValueStringJSON.get(jsonText, className);
        }

        String uri = readString(in);
        try {
            return ValueURI.get(uri);
        } catch (IllegalArgumentException e) {
            throw DbException.get(ErrorCode.DESERIALIZATION_FAILED_1,
                    "Invalid URI: " + uri);
        }
    }

    /**
     * Legacy format version 1 had no version header. The remaining bytes are parsed as the
     * legacy ValueDom / ValueStringJSON payload; a trailing byte or parse failure means the
     * payload was not legacy and the caller reports the unsupported version instead.
     * */
    private Object tryDeserializeLegacy(byte[] bytes, int type) {
        if (type != ValueDom.type && type != ValueStringJSON.type) {
            return null;
        }

        try (DataInputStream in = new DataInputStream(
                new ByteArrayInputStream(bytes, 4, bytes.length - 4))) {
            Object result;
            if (type == ValueDom.type) {
                ValueDomWritable writable = new ValueDomWritable();
                writable.readLegacyFields(in);
                result = writable.get();
            } else {
                String jsonText = in.readUTF();
                String className = in.readUTF();
                result = ValueStringJSON.get(jsonText, className);
            }

            if (in.read() != -1) {
                return null;
            }
            return result;
        } catch (Exception e) {
            return null;
        }
    }

    static void writeString(DataOutputStream out, String value) throws IOException {
        Objects.requireNonNull(value, "value");
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    static String readString(DataInputStream in) throws IOException {
        int length = in.readInt();
        if (length < 0) {
            throw new IOException("Invalid string length: " + length);
        }
        byte[] bytes = new byte[length];
        in.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }
}
