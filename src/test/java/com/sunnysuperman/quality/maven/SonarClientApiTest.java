package com.sunnysuperman.quality.maven;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpServer;

class SonarClientApiTest {
    @Test
    void preservesTheContextPathWithTrailingSlashes() throws IOException, InterruptedException {
        // The API stays under the configured context path after redundant trailing
        // slashes are removed.
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/sonar/api/server/version", exchange -> {
            try (exchange) {
                byte[] body = "\"26.10\"".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        try {
            SonarClient client = new SonarClient("http://127.0.0.1:" + server.getAddress().getPort() + "/sonar///",
                    "fixture-token");
            assertEquals("26.10", client.get("server/version", Map.of(), String.class, false));
        } finally {
            server.stop(0);
        }
    }
}
