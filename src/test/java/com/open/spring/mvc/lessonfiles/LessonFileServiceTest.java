package com.open.spring.mvc.lessonfiles;

import java.util.List;
import org.junit.jupiter.api.*;
import org.springframework.security.core.Authentication;
import com.open.spring.mvc.gist.GistConnectionService;
import com.open.spring.mvc.gist.GistConnectionService.GitHubAccess;
import com.open.spring.mvc.gist.GistException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LessonFileServiceTest {
    private final GistConnectionService connections = mock(GistConnectionService.class);
    private final GitHubContentsClient github = mock(GitHubContentsClient.class);
    private final LessonFileService service = new LessonFileService(connections, github);
    private final Authentication alice = mock(Authentication.class);
    private final String path = "_projects/lessons/javascript/notebooks/2026-12-15-variables.ipynb";

    @BeforeEach void connected() {
        when(connections.access(eq(alice), anyString())).thenReturn(new GitHubAccess("token-a", "alice-gh"));
    }

    @Test void theOwnerIsAlwaysTheCallersOwnGitHubLogin() {
        when(github.forkDefaultBranch("token-a", "alice-gh", "pages")).thenReturn("main");
        when(github.branches("token-a", "alice-gh", "pages")).thenReturn(List.of(new GitHubContentsClient.Branch("main", "c".repeat(40))));
        var fork = service.fork(alice, "pages");
        assertEquals("alice-gh", fork.owner());
        assertEquals(List.of("main"), fork.branches());
    }

    @Test void saveChecksEveryFieldBeforeCallingGitHub() {
        var outside = new LessonFileService.SaveRequest("pages", "main", "_config.yml", "x", null, "Edit");
        assertEquals("LESSON_PATH_INVALID", assertThrows(LessonFileException.class, () -> service.save(alice, outside)).getCode());
        var badSha = new LessonFileService.SaveRequest("pages", "main", path, "{}", "not-a-sha", "Edit");
        assertEquals("LESSON_SHA_INVALID", assertThrows(LessonFileException.class, () -> service.save(alice, badSha)).getCode());
        verifyNoInteractions(github);
    }

    @Test void saveWritesToTheCheckedFork() {
        var request = new LessonFileService.SaveRequest("pages", "main", path, "{}", "", "Add variables lesson");
        when(github.write("token-a", "alice-gh", "pages", "main", path, "{}", null, "Add variables lesson"))
            .thenReturn(new GitHubContentsClient.Saved("d".repeat(40), null));
        assertEquals("d".repeat(40), service.save(alice, request).sha());
        verify(github).forkDefaultBranch("token-a", "alice-gh", "pages");
    }

    @Test void withoutAConnectionTheCallerIsSentToProfile() {
        Authentication bob = mock(Authentication.class);
        when(connections.access(eq(bob), anyString())).thenThrow(new GistException(409, "GIST_CONNECTION_REQUIRED", LessonFileService.CONNECT_FIRST));
        assertEquals(409, assertThrows(GistException.class, () -> service.fork(bob, "pages")).getStatus());
    }

    @Test void theStoredTokenNeverAppearsInText() {
        assertFalse(new GitHubAccess("secret-token", "alice-gh").toString().contains("secret-token"));
    }
}
