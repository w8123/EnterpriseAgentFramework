package com.enterprise.ai.capability.registry;

import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;

public final class RegistryTestSchema {
    private RegistryTestSchema() {}

    static String baseline() throws IOException {
        return Files.readString(Path.of("../../sql/initV2.sql"));
    }

    // H2's MySQL mode lacks HEX(text), used for byte-exact credential comparisons.
    static void installH2Functions(JdbcTemplate jdbc) {
        jdbc.execute("CREATE ALIAS HEX FOR '" + RegistryTestSchema.class.getName() + ".hex'");
    }

    public static String hex(String value) {
        return value == null ? null : HexFormat.of().withUpperCase().formatHex(value.getBytes(StandardCharsets.UTF_8));
    }
}
