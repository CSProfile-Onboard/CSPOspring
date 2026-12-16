package com.open.spring.mvc.lessonfiles;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LessonFileRulesTest {
    @Test void lessonPathsAreNotebooksOrDocsInAProject() {
        assertTrue(LessonFileRules.isLessonPath("_projects/lessons/javascript/notebooks/2026-12-11-javascript-variables-2.ipynb"));
        assertTrue(LessonFileRules.isLessonPath("_projects/lessons/flask/docs/api.md"));
        assertFalse(LessonFileRules.isLessonPath("_config.yml"));
        assertFalse(LessonFileRules.isLessonPath(".github/workflows/deploy.yml"));
        assertFalse(LessonFileRules.isLessonPath("_projects/lessons/javascript/js/app.js"));
        assertFalse(LessonFileRules.isLessonPath("_projects/lessons/javascript/notebooks/../../../Makefile.md"));
        assertFalse(LessonFileRules.isLessonPath("_projects/lessons/javascript/notebooks/.hidden.ipynb"));
        assertFalse(LessonFileRules.isLessonPath("_projects/lessons/javascript/notebooks/sub/x.ipynb"));
    }

    @Test void branchesAndReposFollowGitHubNames() {
        assertEquals("feat/variables", LessonFileRules.branch("feat/variables"));
        assertEquals("pages", LessonFileRules.repo(null));
        for (String bad : new String[] {"../main", "-x", "a//b", "main.lock", "a b", "/main"}) {
            assertEquals("LESSON_BRANCH_INVALID", assertThrows(LessonFileException.class, () -> LessonFileRules.branch(bad)).getCode());
        }
        assertEquals("LESSON_REPO_INVALID", assertThrows(LessonFileException.class, () -> LessonFileRules.repo("..")).getCode());
    }

    @Test void contentAndMessageHaveLimits() {
        assertEquals(413, assertThrows(LessonFileException.class,
            () -> LessonFileRules.content("x".repeat(LessonFileRules.MAX_CONTENT_BYTES + 1))).getStatus());
        assertEquals("LESSON_MESSAGE_INVALID", assertThrows(LessonFileException.class, () -> LessonFileRules.message("  ")).getCode());
        assertEquals("Update variables lesson", LessonFileRules.message(" Update variables lesson "));
    }
}
