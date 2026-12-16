package com.open.spring.mvc.lessonfiles;

import com.open.spring.mvc.gist.GistException;

/** A Lesson Builder file error. It extends GistException so the GitHub connection's handler answers {code, error}. */
public class LessonFileException extends GistException {
    public LessonFileException(int status, String code, String message) {
        super(status, code, message);
    }
}
