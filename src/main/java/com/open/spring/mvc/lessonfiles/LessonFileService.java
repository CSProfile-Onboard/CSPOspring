package com.open.spring.mvc.lessonfiles;

import java.util.List;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import com.open.spring.mvc.gist.GistConnectionService;
import com.open.spring.mvc.gist.GistConnectionService.GitHubAccess;

/**
 * Lesson Builder files in the caller's own fork. The owner is always the GitHub login saved with the
 * caller's token, never a value from the request, and every call checks the repository is a fork of
 * Open-Coding-Society/pages.
 */
@Service
public class LessonFileService {
    public record Fork(String owner, String repo, String defaultBranch, List<String> branches) {}
    public record SaveRequest(String repo, String branch, String path, String content, String sha, String message) {}

    static final String CONNECT_FIRST = "Connect GitHub in Profile Settings (GitHub Gist) to open and save lessons in your fork.";

    private final GistConnectionService connections;
    private final GitHubContentsClient github;

    public LessonFileService(GistConnectionService connections, GitHubContentsClient github) {
        this.connections = connections;
        this.github = github;
    }

    public Fork fork(Authentication authentication, String repoName) {
        GitHubAccess access = connections.access(authentication, CONNECT_FIRST);
        String repo = LessonFileRules.repo(repoName);
        String defaultBranch = github.forkDefaultBranch(access.token(), access.githubUsername(), repo);
        List<String> names = github.branches(access.token(), access.githubUsername(), repo).stream()
            .map(GitHubContentsClient.Branch::name).toList();
        return new Fork(access.githubUsername(), repo, defaultBranch, names);
    }

    public List<String> lessons(Authentication authentication, String repoName, String branchName) {
        GitHubAccess access = connections.access(authentication, CONNECT_FIRST);
        String repo = LessonFileRules.repo(repoName);
        String branch = LessonFileRules.branch(branchName);
        github.forkDefaultBranch(access.token(), access.githubUsername(), repo);
        String sha = github.branches(access.token(), access.githubUsername(), repo).stream()
            .filter(candidate -> candidate.name().equals(branch)).map(GitHubContentsClient.Branch::sha).findFirst()
            .orElseThrow(() -> new LessonFileException(404, "LESSON_NOT_FOUND", "That branch was not found in your fork."));
        return github.lessonPaths(access.token(), access.githubUsername(), repo, sha);
    }

    public GitHubContentsClient.LessonFile read(Authentication authentication, String repoName, String branchName, String pathName) {
        GitHubAccess access = connections.access(authentication, CONNECT_FIRST);
        String repo = LessonFileRules.repo(repoName);
        String branch = LessonFileRules.branch(branchName);
        String path = LessonFileRules.path(pathName);
        github.forkDefaultBranch(access.token(), access.githubUsername(), repo);
        return github.read(access.token(), access.githubUsername(), repo, branch, path);
    }

    public GitHubContentsClient.Saved save(Authentication authentication, SaveRequest request) {
        if (request == null) throw new LessonFileException(400, "LESSON_CONTENT_INVALID", "The lesson is empty.");
        GitHubAccess access = connections.access(authentication, CONNECT_FIRST);
        String repo = LessonFileRules.repo(request.repo());
        String branch = LessonFileRules.branch(request.branch());
        String path = LessonFileRules.path(request.path());
        String content = LessonFileRules.content(request.content());
        String message = LessonFileRules.message(request.message());
        String sha = request.sha() == null || request.sha().isBlank() ? null : request.sha();
        if (sha != null && !sha.matches("[a-f0-9]{40}")) {
            throw new LessonFileException(400, "LESSON_SHA_INVALID", "Open the lesson again before saving.");
        }
        github.forkDefaultBranch(access.token(), access.githubUsername(), repo);
        return github.write(access.token(), access.githubUsername(), repo, branch, path, content, sha, message);
    }
}
