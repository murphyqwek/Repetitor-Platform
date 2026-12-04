package tutor.notificationservice;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectReader;

final class KafkaEventJson {
    private KafkaEventJson() {}

    static UUID recordId(String topic, int partition, long offset) {
        return UUID.nameUUIDFromBytes((topic + ":" + partition + ":" + offset).getBytes(StandardCharsets.UTF_8));
    }

    static JsonNode object(ObjectReader reader, byte[] payload) throws CharacterCodingException {
        if (payload == null || payload.length > 65_536) throw new IllegalArgumentException();
        JsonNode node = reader.readTree(utf8(payload));
        if (node == null || !node.isObject()) throw new IllegalArgumentException();
        return node;
    }

    static void requireKey(byte[] key, UUID id) throws CharacterCodingException {
        if (key == null || !id.toString().equals(utf8(key))) throw new IllegalArgumentException();
    }

    static String text(JsonNode root, String field) {
        String value = optionalText(root, field);
        if (value == null) throw new IllegalArgumentException();
        return value;
    }

    static String optionalText(JsonNode root, String field) {
        var node = root.path(field);
        if (node.isMissingNode() || node.isNull()) return null;
        if (!node.isString()) throw new IllegalArgumentException();
        return node.asString();
    }

    static UUID uuid(String text) {
        UUID id = UUID.fromString(text);
        if (!id.toString().equals(text)) throw new IllegalArgumentException();
        return id;
    }

    static Instant instant(String value) {
        if (value.length() < 20 || value.length() > 30 || value.charAt(4) != '-' || !value.endsWith("Z")) {
            throw new IllegalArgumentException();
        }
        return Instant.parse(value);
    }

    private static String utf8(byte[] value) throws CharacterCodingException {
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(value)).toString();
    }
}
