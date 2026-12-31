package com.myhd2.hd2objectives.core;

import java.util.Map;

/** Compatibility facade delegating to the single shared strict JSON parser. */
public final class Json {

    public static final class JsonException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        public JsonException(String message) { super(message); }
    }

    private Json() {
    }

    public static Object parse(String text) {
        try {
            return com.myhd2.hd2protocol.Json.parse(text, 32);
        } catch (com.myhd2.hd2protocol.Json.JsonException e) {
            throw new JsonException(e.getMessage());
        }
    }

    public static Map<String, Object> parseObject(String text) {
        try {
            return com.myhd2.hd2protocol.Json.parseObject(text, 32);
        } catch (com.myhd2.hd2protocol.Json.JsonException e) {
            throw new JsonException(e.getMessage());
        }
    }

    public static String describe(Object value) {
        return com.myhd2.hd2protocol.Json.describe(value);
    }
}
