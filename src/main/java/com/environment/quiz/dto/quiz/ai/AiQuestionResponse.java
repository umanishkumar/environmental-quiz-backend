package com.environment.quiz.dto.quiz.ai;

import java.util.List;

/**
 * One generated question. "scenario" comes first so the model writes the case
 * before the question that depends on it. It is an empty string for plain MCQ.
 */
public record AiQuestionResponse(
        String scenario,
        String question,
        List<String> options,
        String correctAnswer,
        String explanation,
        String hint
) {}