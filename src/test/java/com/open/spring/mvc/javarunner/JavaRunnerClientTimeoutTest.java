package com.open.spring.mvc.javarunner;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/**
 * The call to the code runner has a time limit: a runner that stops answering must end the
 * request with a timeout, not hold it until the proxy in front of Spring gives up.
 */
class JavaRunnerClientTimeoutTest {

    private HttpServer server;
    private final CountDownLatch release = new CountDownLatch(1);

    @BeforeEach
    void startRunnerThatNeverAnswers() throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/java", exchange -> {
            try {
                release.await();
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        release.countDown();
        server.stop(0);
    }

    private String runnerUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/java";
    }

    @Test
    void aRunnerThatNeverAnswersEndsWithATimeout() {
        RestClient client = JavaRunnerApiController.runnerClient(RestClient.builder(), 500, 500);

        Exception failure = assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
            try {
                client.post()
                        .uri(runnerUrl())
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(Map.of("code", "public class A { }"))
                        .retrieve()
                        .body(new ParameterizedTypeReference<Map<String, String>>() { });
                return null;
            } catch (Exception e) {
                return e;
            }
        });

        assertTrue(failure != null, "the call should have timed out");
        assertTrue(JavaRunnerApiController.isTimeout(failure), "the failure should be a timeout: " + failure);
    }

    @Test
    void onlyATimeoutCountsAsOne() {
        assertTrue(JavaRunnerApiController.isTimeout(
                new RuntimeException("wrapped", new IOException("outer", new java.net.SocketTimeoutException()))));
        assertFalse(JavaRunnerApiController.isTimeout(new RuntimeException("refused", new java.net.ConnectException())));
        assertFalse(JavaRunnerApiController.isTimeout(new RuntimeException("no cause")));
    }
}
