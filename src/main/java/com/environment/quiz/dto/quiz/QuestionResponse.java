package com.environment.quiz.dto.quiz;

import java.util.List;

public record QuestionResponse(
        Long id,
        String scenario, // short per-question case from the old design; null for the new one-case quizzes
        String questionText,
        List<QuestionOptionResponse> options
        // no correctAnswer, no explanation, no hint here — those are revealed only
        // after submission (explanation) or on request (hint)
) {}