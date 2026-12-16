package com.open.spring.mvc.toolchain;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * The words and settings of the Toolchain Trail terminal, read from data/toolchain-terminal.json.
 * The local agent (scripts/toolchain_terminal.py in the pages repository) checks and draws them.
 * This is display text only: the agent never runs anything it receives here.
 */
@Service
public class ToolchainTerminalService {
    static final String CONTENT_FILE = "data/toolchain-terminal.json";

    private final JsonNode content;

    /** Reads the file once; a missing or malformed file stops startup instead of reaching students. */
    public ToolchainTerminalService() {
        try (InputStream file = new ClassPathResource(CONTENT_FILE).getInputStream()) {
            content = new ObjectMapper().readTree(file);
        } catch (IOException error) {
            throw new UncheckedIOException("Could not read " + CONTENT_FILE, error);
        }
    }

    public JsonNode content() {
        return content;
    }
}
