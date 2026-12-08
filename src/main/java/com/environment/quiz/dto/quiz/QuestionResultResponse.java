package com.environment.quiz.dto.quiz;

public record QuestionResultResponse(
        Long questionId,
        String scenario, // null for plain MCQ questions
        String questionText,
        String selectedOptionText, // null if skipped
        String correctOptionText,
        boolean correct,
        String explanation
) {}