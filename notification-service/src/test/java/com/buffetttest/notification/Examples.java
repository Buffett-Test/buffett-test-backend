package com.buffetttest.notification;

import java.io.IOException;
import java.io.InputStream;
import java.util.Map;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** The architecture example bodies under {@code /examples} and the JSON mapper the tests share. */
public final class Examples {

	public static final JsonMapper JSON = JsonMapper.builder().build();

	private Examples() {}

	public static Map<String, Object> example(String name) {
		try (InputStream in = Examples.class.getResourceAsStream("/examples/" + name + ".json")) {
			return JSON.readValue(in, new TypeReference<Map<String, Object>>() {});
		} catch (IOException ex) {
			throw new IllegalStateException(ex);
		}
	}
}
