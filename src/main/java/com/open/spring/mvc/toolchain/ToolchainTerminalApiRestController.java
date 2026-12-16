package com.open.spring.mvc.toolchain;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.fasterxml.jackson.databind.JsonNode;

/** Serves the text of the Toolchain Trail terminal. Public: it holds nothing about any student. */
@RestController
@RequestMapping("/api/toolchain")
public class ToolchainTerminalApiRestController {
    private final ToolchainTerminalService service;

    public ToolchainTerminalApiRestController(ToolchainTerminalService service) {
        this.service = service;
    }

    /** GET /api/toolchain/terminal - the local agent loads this right after pairing. */
    @GetMapping("/terminal")
    public JsonNode terminal() {
        return service.content();
    }
}
