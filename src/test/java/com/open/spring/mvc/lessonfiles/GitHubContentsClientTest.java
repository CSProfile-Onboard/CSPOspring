package com.open.spring.mvc.lessonfiles;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.jupiter.api.*;
import org.springframework.http.*;
import org.springframework.web.client.RestTemplate;
import org.springframework.test.web.client.MockRestServiceServer;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;
import static org.junit.jupiter.api.Assertions.*;

class GitHubContentsClientTest {
    private final RestTemplate rest = new RestTemplate();
    private final MockRestServiceServer server = MockRestServiceServer.createServer(rest);
    private final GitHubContentsClient client = new GitHubContentsClient(rest);
    private final String token = "ghp_example_fixture_not_a_real_token";
    private final String path = "_projects/lessons/javascript/notebooks/2026-12-15-variables.ipynb";
    private final String fileUrl = "https://api.github.com/repos/alice/pages/contents/_projects/lessons/javascript/notebooks/2026-12-15-variables.ipynb";
    private final String sha = "a".repeat(40);
    @AfterEach void verify() { server.verify(); }

    @Test void acceptsOnlyForksOfThePagesRepository() {
        server.expect(requestTo("https://api.github.com/repos/alice/pages")).andExpect(header("Authorization", "Bearer " + token))
            .andRespond(withSuccess("{\"fork\":true,\"default_branch\":\"main\",\"parent\":{\"full_name\":\"Open-Coding-Society/pages\"}}", MediaType.APPLICATION_JSON));
        assertEquals("main", client.forkDefaultBranch(token, "alice", "pages"));
    }

    @Test void refusesARepositoryThatIsNotAPagesFork() {
        server.expect(requestTo("https://api.github.com/repos/alice/pages"))
            .andRespond(withSuccess("{\"fork\":false,\"default_branch\":\"main\"}", MediaType.APPLICATION_JSON));
        assertEquals("LESSON_NOT_A_FORK", assertThrows(LessonFileException.class, () -> client.forkDefaultBranch(token, "alice", "pages")).getCode());
    }

    @Test void listsOnlyLessonFilesFromTheBranchTree() {
        server.expect(requestTo("https://api.github.com/repos/alice/pages/git/trees/" + sha + "?recursive=1"))
            .andRespond(withSuccess("{\"tree\":[{\"type\":\"blob\",\"path\":\"" + path + "\"},{\"type\":\"blob\",\"path\":\"_config.yml\"},"
                + "{\"type\":\"tree\",\"path\":\"_projects/lessons/javascript/notebooks\"}]}", MediaType.APPLICATION_JSON));
        assertEquals(java.util.List.of(path), client.lessonPaths(token, "alice", "pages", sha));
    }

    @Test void readsTheFileWithItsRevision() {
        String encoded = Base64.getMimeEncoder().encodeToString("{\"cells\":[]}\n".getBytes(StandardCharsets.UTF_8));
        server.expect(requestTo(fileUrl + "?ref=feat/variables")).andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess("{\"type\":\"file\",\"sha\":\"" + sha + "\",\"encoding\":\"base64\",\"content\":\""
                + encoded.replace("\r\n", "\\n") + "\"}", MediaType.APPLICATION_JSON));
        var file = client.read(token, "alice", "pages", "feat/variables", path);
        assertEquals(sha, file.sha());
        assertEquals("{\"cells\":[]}\n", file.content());
    }

    @Test void saveSendsTheOpenedRevision() {
        server.expect(requestTo(fileUrl)).andExpect(method(HttpMethod.PUT)).andExpect(jsonPath("$.sha").value(sha))
            .andExpect(jsonPath("$.branch").value("main")).andExpect(jsonPath("$.message").value("Update lesson"))
            .andRespond(withSuccess("{\"content\":{\"sha\":\"" + "b".repeat(40) + "\"},\"commit\":{\"html_url\":\"https://github.com/alice/pages/commit/1\"}}", MediaType.APPLICATION_JSON));
        var saved = client.write(token, "alice", "pages", "main", path, "{}", sha, "Update lesson");
        assertEquals("b".repeat(40), saved.sha());
        assertEquals("https://github.com/alice/pages/commit/1", saved.commitUrl());
    }

    @Test void saveReportsAFileThatChangedOnGitHub() {
        server.expect(requestTo(fileUrl)).andRespond(withStatus(HttpStatus.CONFLICT));
        assertEquals("LESSON_FILE_CHANGED", assertThrows(LessonFileException.class,
            () -> client.write(token, "alice", "pages", "main", path, "{}", sha, "Update lesson")).getCode());
    }

    @Test void creatingNeverOverwritesAnExistingFile() {
        server.expect(requestTo(fileUrl)).andExpect(method(HttpMethod.PUT)).andExpect(jsonPath("$.sha").doesNotExist())
            .andRespond(withStatus(HttpStatus.UNPROCESSABLE_ENTITY));
        assertEquals("LESSON_FILE_EXISTS", assertThrows(LessonFileException.class,
            () -> client.write(token, "alice", "pages", "main", path, "{}", null, "Add lesson")).getCode());
    }

    @Test void aTokenWithoutWriteAccessSaysHowToFixIt() {
        server.expect(requestTo(fileUrl)).andRespond(withStatus(HttpStatus.FORBIDDEN));
        var error = assertThrows(LessonFileException.class, () -> client.write(token, "alice", "pages", "main", path, "{}", sha, "x"));
        assertEquals("LESSON_PERMISSION_REQUIRED", error.getCode());
        assertTrue(error.getMessage().contains("Contents read and write"));
        assertFalse(error.getMessage().contains(token));
    }
}
