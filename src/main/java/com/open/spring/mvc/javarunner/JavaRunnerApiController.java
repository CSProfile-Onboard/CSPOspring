package com.open.spring.mvc.javarunner;

import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import io.github.cdimascio.dotenv.Dotenv;

import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.SocketTimeoutException;
import java.util.Map;

@RestController
@RequestMapping("/run")
public class JavaRunnerApiController {

    // The runner answers within a few seconds (3s to compile, 3s to run). Without
    // these limits a runner that stops answering holds this request until the proxy
    // in front of Spring gives up.
    private static final int CONNECT_TIMEOUT_MS = 3000;
    private static final int READ_TIMEOUT_MS = 15000;

    private final LocalJavaRunner localJavaRunner;
    private final RestClient restClient;
    private final boolean isProduction;
    private final String runnerUrl;

    public JavaRunnerApiController(RestClient.Builder builder, LocalJavaRunner localJavaRunner) {
        this.restClient = runnerClient(builder, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
        this.localJavaRunner = localJavaRunner;

        final Dotenv dotenv = Dotenv.load();

        this.isProduction = Boolean.parseBoolean(dotenv.get("IS_PRODUCTION", "false"));

        this.runnerUrl = dotenv.get("JAVA_RUNNER_URL", "http://code_runner:8592");
    }

    static RestClient runnerClient(RestClient.Builder builder, int connectTimeoutMs, int readTimeoutMs) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(connectTimeoutMs);
        factory.setReadTimeout(readTimeoutMs);

        return builder.requestFactory(factory).build();
    }

    // Spring wraps a read timeout in different exceptions depending on when it happens,
    // so look for it anywhere in the chain.
    static boolean isTimeout(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SocketTimeoutException) {
                return true;
            }
        }

        return false;
    }

    @PostMapping("/java")
    public ResponseEntity<Map<String, String>> runJava(
            @RequestBody Map<String, String> body) {

        if (isProduction) {
            return runInDocker(body);
        }

        return runLocally(body);
    }

    private ResponseEntity<Map<String, String>> runInDocker(
            Map<String, String> body) {

        try {
            Map<String, String> response =
                    restClient.post()
                            .uri(runnerUrl + "/java")
                            .contentType(MediaType.APPLICATION_JSON)
                            .body(body)
                            .retrieve()
                            .body(new ParameterizedTypeReference<>() {});

            return ResponseEntity.ok(response);

        } catch (Exception e) {
            if (isTimeout(e)) {
                return ResponseEntity
                        .status(HttpStatus.GATEWAY_TIMEOUT)
                        .body(Map.of(
                                "output",
                                "The Java runner took too long to answer. Please try again."
                        ));
            }

            return ResponseEntity
                    .status(HttpStatus.BAD_GATEWAY)
                    .body(Map.of(
                            "output",
                            "Could not connect to Java runner: "
                                    + e.getMessage()
                    ));
        }
    }

    private ResponseEntity<Map<String, String>> runLocally(
            Map<String, String> body) {

        try {
            String output = localJavaRunner.run(body);

            return ResponseEntity.ok(Map.of(
                    "output",
                    output
            ));

        } catch (Exception e) {
            return ResponseEntity
                    .status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of(
                            "output",
                            "Could not run Java locally: "
                                    + e.getMessage()
                    ));
        }
    }
}
