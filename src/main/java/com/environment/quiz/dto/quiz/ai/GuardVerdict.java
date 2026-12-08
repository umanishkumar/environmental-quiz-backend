package com.environment.quiz.dto.quiz.ai;

/** Structured answer of the environment-only classifier. */
public record GuardVerdict(
        boolean environmental,
        double confidence,
        String reason,
        String topicLabel
) {}