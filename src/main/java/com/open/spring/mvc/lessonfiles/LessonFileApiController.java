package com.open.spring.mvc.lessonfiles;

import java.util.List;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import com.open.spring.mvc.gist.GistRequestGuard;

/**
 * The Lesson Builder's Open from GitHub and Save to GitHub (pages' /lesson-builder/edit/). Reads and writes
 * only lesson files in the caller's own fork, with the GitHub token they saved in Profile.
 */
@RestController
@RequestMapping("/api/lesson-files")
@PreAuthorize("isAuthenticated()")
public class LessonFileApiController {
    private final LessonFileService service;
    private final GistRequestGuard guard;

    public LessonFileApiController(LessonFileService service, GistRequestGuard guard) {
        this.service = service;
        this.guard = guard;
    }

    @GetMapping("/fork")
    public ResponseEntity<LessonFileService.Fork> fork(Authentication authentication,
            @RequestParam(defaultValue = "pages") String repo) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.fork(authentication, repo));
    }

    @GetMapping("/lessons")
    public ResponseEntity<List<String>> lessons(Authentication authentication,
            @RequestParam String repo, @RequestParam String branch) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.lessons(authentication, repo, branch));
    }

    @GetMapping("/file")
    public ResponseEntity<GitHubContentsClient.LessonFile> read(Authentication authentication,
            @RequestParam String repo, @RequestParam String branch, @RequestParam String path) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.read(authentication, repo, branch, path));
    }

    @PutMapping(value = "/file", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<GitHubContentsClient.Saved> save(Authentication authentication,
            @RequestBody LessonFileService.SaveRequest body, HttpServletRequest request) {
        guard.validate(request);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.save(authentication, body));
    }
}
