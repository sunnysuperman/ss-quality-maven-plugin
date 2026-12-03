package com.sunnysuperman.quality.maven;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.stream.Collectors;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.Strictness;

final class SonarClient {
    private static final Duration TIMEOUT = Duration.ofSeconds(30);
    private static final Gson JSON = new GsonBuilder().setStrictness(Strictness.STRICT).create();

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
    private final URI base;
    private final String authorization;

    SonarClient(String server, String token) {
        base = apiBase(server);
        authorization = "Basic " + Base64.getEncoder().encodeToString((token + ':').getBytes(StandardCharsets.UTF_8));
    }

    <T> T get(String endpoint, Map<String, String> parameters, Class<T> responseType, boolean allowMissing)
            throws IOException, InterruptedException {
        HttpRequest request = request(endpoint + '?' + encode(parameters)).GET().build();
        String response = send(endpoint, request, allowMissing);
        return response == null ? null : JSON.fromJson(response, responseType);
    }

    void post(String endpoint, Map<String, String> parameters) throws IOException, InterruptedException {
        HttpRequest request = request(endpoint).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(encode(parameters))).build();
        send(endpoint, request, false);
    }

    private HttpRequest.Builder request(String endpoint) {
        return HttpRequest.newBuilder(base.resolve(endpoint)).header("Authorization", authorization).timeout(TIMEOUT);
    }

    private String send(String endpoint, HttpRequest request, boolean allowMissing)
            throws IOException, InterruptedException {
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        int status = response.statusCode();
        if (allowMissing && status == 404) {
            return null;
        }
        if (status == 401 || status == 403) {
            throw new IOException(endpoint + " returned HTTP " + status
                    + "; set SONAR_ADMIN_TOKEN with SonarQube configuration permissions");
        }
        if (status < 200 || status >= 300) {
            throw new IOException(endpoint + " returned HTTP " + status);
        }
        return response.body();
    }

    private static URI apiBase(String server) {
        URI uri;
        try {
            uri = new URI(server == null ? "" : server);
        } catch (java.net.URISyntaxException e) {
            throw new IllegalArgumentException("Set a valid sonar.host.url or SONAR_HOST_URL");
        }
        if (!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                || uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null
                || uri.getFragment() != null) {
            throw new IllegalArgumentException("Set a valid sonar.host.url or SONAR_HOST_URL");
        }
        String base = uri.toString();
        int end = base.length();
        while (end > 0 && base.charAt(end - 1) == '/') {
            end--;
        }
        return URI.create(base.substring(0, end) + "/api/");
    }

    private static String encode(Map<String, String> parameters) {
        return parameters.entrySet().stream().map(entry -> URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8)
                + '=' + URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8)).collect(Collectors.joining("&"));
    }
}
