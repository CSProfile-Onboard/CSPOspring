package com.open.spring.mvc.lessonfiles;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.util.Timeout;
import org.springframework.http.*;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.*;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Reads and writes lesson files in a student's fork through GitHub's REST API, with the student's own
 * token. Callers pass values already checked by LessonFileRules. GitHub's file revision (sha) is how a
 * save notices that the file changed on GitHub since the student opened it.
 */
@Service
public class GitHubContentsClient {
    public record Branch(String name, String sha) {}
    public record LessonFile(String path, String sha, String content) {}
    public record Saved(String sha, String commitUrl) {}

    private final RestTemplate rest;

    public GitHubContentsClient() {
        var timeout = Timeout.ofSeconds(15);
        var config = RequestConfig.custom().setResponseTimeout(timeout).setConnectionRequestTimeout(timeout).build();
        var connections = PoolingHttpClientConnectionManagerBuilder.create()
            .setDefaultConnectionConfig(ConnectionConfig.custom().setConnectTimeout(timeout).build()).build();
        rest = new RestTemplate(new HttpComponentsClientHttpRequestFactory(HttpClients.custom()
            .setConnectionManager(connections).setDefaultRequestConfig(config).disableRedirectHandling().build()));
    }

    GitHubContentsClient(RestTemplate rest) { this.rest = rest; }

    /** The fork's default branch, after checking it is a fork of Open-Coding-Society/pages. */
    public String forkDefaultBranch(String token, String owner, String repo) {
        Map<?, ?> body = request(uri("repos", owner, repo), HttpMethod.GET, token, null, "repository").getBody();
        if (body == null) throw invalidResponse();
        Object parent = body.get("parent");
        String parentName = parent instanceof Map<?, ?> map && map.get("full_name") instanceof String name ? name : "";
        if (!Boolean.TRUE.equals(body.get("fork")) || !parentName.equalsIgnoreCase(LessonFileRules.UPSTREAM)) {
            throw new LessonFileException(400, "LESSON_NOT_A_FORK",
                owner + "/" + repo + " is not a fork of " + LessonFileRules.UPSTREAM + ". Fork it on GitHub first.");
        }
        if (!(body.get("default_branch") instanceof String branch)) throw invalidResponse();
        return branch;
    }

    /** Up to 100 branches, which is one page of GitHub's list. */
    public List<Branch> branches(String token, String owner, String repo) {
        URI uri = UriComponentsBuilder.fromUri(uri("repos", owner, repo, "branches")).queryParam("per_page", 100).build(true).toUri();
        ResponseEntity<List> response = requestList(uri, token, "repository");
        List<Branch> branches = new ArrayList<>();
        for (Object item : response.getBody() == null ? List.of() : response.getBody()) {
            if (item instanceof Map<?, ?> branch && branch.get("name") instanceof String name
                    && branch.get("commit") instanceof Map<?, ?> commit && commit.get("sha") instanceof String sha) {
                branches.add(new Branch(name, sha));
            }
        }
        return branches;
    }

    /** Every lesson file on a branch, read from the branch's tree in one request. */
    public List<String> lessonPaths(String token, String owner, String repo, String commitSha) {
        URI uri = UriComponentsBuilder.fromUri(uri("repos", owner, repo, "git", "trees", commitSha))
            .queryParam("recursive", 1).build(true).toUri();
        Map<?, ?> body = request(uri, HttpMethod.GET, token, null, "branch").getBody();
        if (body == null || !(body.get("tree") instanceof List<?> tree)) throw invalidResponse();
        List<String> paths = new ArrayList<>();
        for (Object item : tree) {
            if (item instanceof Map<?, ?> entry && "blob".equals(entry.get("type"))
                    && entry.get("path") instanceof String path && LessonFileRules.isLessonPath(path)) {
                paths.add(path);
            }
        }
        paths.sort(String::compareTo);
        return paths;
    }

    public LessonFile read(String token, String owner, String repo, String branch, String path) {
        Map<?, ?> body = request(contentsUri(owner, repo, path, branch), HttpMethod.GET, token, null, "file").getBody();
        if (body == null || !"file".equals(body.get("type")) || !(body.get("sha") instanceof String sha)) throw invalidResponse();
        if (!"base64".equals(body.get("encoding")) || !(body.get("content") instanceof String encoded)) {
            throw new LessonFileException(413, "LESSON_TOO_LARGE", "The lesson is over 1 MB, too large to open here.");
        }
        String content = new String(Base64.getMimeDecoder().decode(encoded), StandardCharsets.UTF_8);
        return new LessonFile(path, sha, content);
    }

    /**
     * Commits one file. With a sha it replaces that revision and fails if the file changed since; without
     * one it creates the file and fails if it already exists, so a save never overwrites by surprise.
     */
    public Saved write(String token, String owner, String repo, String branch, String path,
            String content, String sha, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("message", message);
        body.put("content", Base64.getEncoder().encodeToString(content.getBytes(StandardCharsets.UTF_8)));
        body.put("branch", branch);
        if (sha != null) body.put("sha", sha);
        Map<?, ?> reply;
        try {
            reply = request(contentsUri(owner, repo, path, null), HttpMethod.PUT, token, body, "file").getBody();
        } catch (LessonFileException e) {
            if ("LESSON_GITHUB_REJECTED".equals(e.getCode()) && sha == null) {
                throw new LessonFileException(409, "LESSON_FILE_EXISTS",
                    "A file with this name is already in your fork. Choose another name.");
            }
            throw e;
        }
        if (reply == null || !(reply.get("content") instanceof Map<?, ?> file) || !(file.get("sha") instanceof String newSha)) {
            throw invalidResponse();
        }
        String commitUrl = reply.get("commit") instanceof Map<?, ?> commit && commit.get("html_url") instanceof String url
            && url.startsWith("https://github.com/") ? url : null;
        return new Saved(newSha, commitUrl);
    }

    private static URI uri(String... segments) {
        return UriComponentsBuilder.fromHttpUrl("https://api.github.com").pathSegment(segments).encode().build().toUri();
    }

    private static URI contentsUri(String owner, String repo, String path, String ref) {
        var builder = UriComponentsBuilder.fromHttpUrl("https://api.github.com")
            .pathSegment("repos", owner, repo, "contents").pathSegment(path.split("/"));
        if (ref != null) builder.queryParam("ref", ref);
        return builder.encode().build().toUri();
    }

    private ResponseEntity<Map> request(URI uri, HttpMethod method, String token, Object body, String missing) {
        try {
            var response = rest.exchange(uri, method, new HttpEntity<>(body, headers(token)), Map.class);
            if (!response.getStatusCode().is2xxSuccessful()) throw invalidResponse();
            return response;
        } catch (HttpStatusCodeException e) {
            throw failure(e, missing);
        } catch (RestClientException e) {
            // Never pass an exception body on: it could contain the credential.
            throw new LessonFileException(502, "GITHUB_UNAVAILABLE", "GitHub could not be reached. Try again later.");
        }
    }

    private ResponseEntity<List> requestList(URI uri, String token, String missing) {
        try {
            var response = rest.exchange(uri, HttpMethod.GET, new HttpEntity<>(headers(token)), List.class);
            if (!response.getStatusCode().is2xxSuccessful()) throw invalidResponse();
            return response;
        } catch (HttpStatusCodeException e) {
            throw failure(e, missing);
        } catch (RestClientException e) {
            throw new LessonFileException(502, "GITHUB_UNAVAILABLE", "GitHub could not be reached. Try again later.");
        }
    }

    private static HttpHeaders headers(String token) {
        var headers = new HttpHeaders();
        headers.set("Accept", "application/vnd.github+json");
        headers.set("X-GitHub-Api-Version", "2022-11-28");
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(token);
        return headers;
    }

    private static LessonFileException failure(HttpStatusCodeException e, String missing) {
        int status = e.getStatusCode().value();
        var headers = e.getResponseHeaders();
        if (status == 429 || (status == 403 && headers != null
                && ("0".equals(headers.getFirst("X-RateLimit-Remaining")) || headers.containsKey("Retry-After")))) {
            return new LessonFileException(429, "GITHUB_RATE_LIMITED", "GitHub request limit reached. Try again later.");
        }
        if (status == 401) {
            return new LessonFileException(403, "GIST_TOKEN_INVALID", "GitHub token expired or was revoked. Replace it in Profile Settings.");
        }
        if (status == 403) {
            return new LessonFileException(403, "LESSON_PERMISSION_REQUIRED",
                "Your GitHub token can't change files in this fork. In Profile Settings, replace it with one that also has "
                + "Contents read and write for your fork (or the public_repo scope).");
        }
        if (status == 404) return new LessonFileException(404, "LESSON_NOT_FOUND", "That " + missing + " was not found in your fork.");
        if (status == 409) {
            return new LessonFileException(409, "LESSON_FILE_CHANGED",
                "This lesson changed on GitHub since you opened it. Open it again, or save yours under another name.");
        }
        if (status == 422) return new LessonFileException(400, "LESSON_GITHUB_REJECTED", "GitHub rejected the change.");
        return new LessonFileException(502, "GITHUB_UNAVAILABLE", "GitHub is unavailable. Try again later.");
    }

    private static LessonFileException invalidResponse() {
        return new LessonFileException(502, "GITHUB_INVALID_RESPONSE", "GitHub returned an unexpected response.");
    }
}
