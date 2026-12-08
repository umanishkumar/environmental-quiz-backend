package com.environment.quiz.exception;

/** Thrown when a custom topic or an uploaded document is not about the environment. */
public class OffTopicException extends RuntimeException {
    public OffTopicException(String message) {
        super(message);
    }
}