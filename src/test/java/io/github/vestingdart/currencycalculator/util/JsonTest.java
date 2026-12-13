package io.github.vestingdart.currencycalculator.util;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JsonTest {

    private static JsonNode json(String text) throws JsonProcessingException {
        return Json.parse(text);
    }

    @Test
    void readsNumbersAndNumericStrings() throws JsonProcessingException {
        JsonNode node = json("{\"a\": 1.5, \"b\": \"2.25\", \"c\": \" 3 \", \"d\": 42}");

        assertThat(Json.number(node, "a")).contains(1.5);
        assertThat(Json.number(node, "b")).contains(2.25); // Coinbase sends prices as strings
        assertThat(Json.number(node, "c")).contains(3.0);
        assertThat(Json.number(node, "d")).contains(42.0);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"a\": null}", "{}", "{\"a\": \"abc\"}", "{\"a\": \"\"}", "{\"a\": \"NaN\"}",
            "{\"a\": \"Infinity\"}", "{\"a\": true}", "{\"a\": {}}", "{\"a\": [1]}"})
    void aMissingOrBrokenNumberIsEmpty(String text) throws JsonProcessingException {
        assertThat(Json.number(json(text), "a")).isEmpty();
    }

    @Test
    void neverThrowsForMissingNodes() {
        assertThat(Json.number(null, "a")).isEmpty();
        assertThat(Json.number(null)).isEmpty();
        assertThat(Json.text(null, "a")).isEmpty();
        assertThat(Json.integer(null, "a")).isEmpty();
    }

    @Test
    void readsTexts() throws JsonProcessingException {
        JsonNode node = json("{\"name\": \"Gold\", \"blank\": \"  \", \"none\": null, \"number\": 5}");

        assertThat(Json.text(node, "name")).contains("Gold");
        assertThat(Json.text(node, "blank")).isEmpty();
        assertThat(Json.text(node, "none")).isEmpty();
        assertThat(Json.text(node, "missing")).isEmpty();
        assertThat(Json.text(node, "number")).contains("5");
    }

    @Test
    void readsIntegersSuchAsTimestamps() throws JsonProcessingException {
        JsonNode node = json("{\"t\": 1765540800, \"s\": \"1765540800\", \"f\": 1.9}");

        assertThat(Json.integer(node, "t")).contains(1_765_540_800L);
        assertThat(Json.integer(node, "s")).contains(1_765_540_800L);
        assertThat(Json.integer(node, "f")).contains(1L);
    }

    /** A record as the server sends it. */
    record Price(String code, double value, List<String> tags) {
    }

    @Test
    void writesRecordsMapsAndListsCompactly() {
        assertThat(Json.write(new Price("XAU", 3456.5, List.of("metal"))))
                .isEqualTo("{\"code\":\"XAU\",\"value\":3456.5,\"tags\":[\"metal\"]}");
        assertThat(Json.write(Map.of("ok", true))).isEqualTo("{\"ok\":true}");
        assertThat(Json.write(List.of(1, 2))).isEqualTo("[1,2]");
    }

    @Test
    void invalidJsonIsAnError() {
        assertThatThrownBy(() -> Json.parse("{\"a\": ")).isInstanceOf(JsonProcessingException.class);
        assertThatThrownBy(() -> Json.parse("<html>")).isInstanceOf(JsonProcessingException.class);
    }

    @Test
    void ignoresUnknownFieldsWhenReadingRecords() throws JsonProcessingException {
        Price price = Json.MAPPER.readValue("{\"code\":\"XAG\",\"value\":40.5,\"tags\":[],\"new\":1}", Price.class);

        assertThat(price).isEqualTo(new Price("XAG", 40.5, List.of()));
    }
}
