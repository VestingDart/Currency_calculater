package io.github.vestingdart.currencycalculator.util;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.util.Optional;

/**
 * Shared Jackson {@link ObjectMapper} plus a few null-safe helpers for reading API responses.
 *
 * <p>The helpers never throw on missing or {@code null} fields - external APIs change and leave
 * fields out all the time, so parsers check the returned {@link Optional}s instead.
 */
public final class Json {

    /** Thread-safe once configured; shared by the whole application. */
    public static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
            .configure(SerializationFeature.FAIL_ON_EMPTY_BEANS, false);

    private Json() {
    }

    /** Parses a JSON document; throws {@link JsonProcessingException} for invalid JSON. */
    public static JsonNode parse(String json) throws JsonProcessingException {
        return MAPPER.readTree(json);
    }

    /** Serialises any object (records, maps, lists) to a compact JSON string. */
    public static String write(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not serialise " + value.getClass().getSimpleName(), e);
        }
    }

    /**
     * Reads a numeric field. Accepts JSON numbers and numeric strings (some APIs, e.g. Coinbase,
     * send prices as strings). Returns empty for missing, {@code null}, non-numeric or non-finite values.
     */
    public static Optional<Double> number(JsonNode node, String field) {
        if (node == null) {
            return Optional.empty();
        }
        return number(node.get(field));
    }

    /** Same as {@link #number(JsonNode, String)} for a node that is itself the value. */
    public static Optional<Double> number(JsonNode value) {
        if (value == null || value.isNull() || value.isMissingNode()) {
            return Optional.empty();
        }
        double result;
        if (value.isNumber()) {
            result = value.asDouble();
        } else if (value.isTextual()) {
            try {
                result = Double.parseDouble(value.asText().trim());
            } catch (NumberFormatException e) {
                return Optional.empty();
            }
        } else {
            return Optional.empty();
        }
        return Double.isFinite(result) ? Optional.of(result) : Optional.empty();
    }

    /** Reads a text field; empty for missing / {@code null} / blank values. */
    public static Optional<String> text(JsonNode node, String field) {
        if (node == null) {
            return Optional.empty();
        }
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || value.isMissingNode()) {
            return Optional.empty();
        }
        String text = value.asText();
        return text == null || text.isBlank() ? Optional.empty() : Optional.of(text);
    }

    /** Reads an integral field (e.g. a UNIX timestamp); also accepts numeric strings. */
    public static Optional<Long> integer(JsonNode node, String field) {
        return number(node, field).map(Double::longValue);
    }
}
