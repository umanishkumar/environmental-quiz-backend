package com.environment.quiz.dto.quiz;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record QuizGenerationRequest(

        @NotBlank(message = "Topic is required")
        @Size(max = 100, message = "Topic cannot exceed 100 characters")
        String topic,

        @NotNull(message = "Difficulty is required")
        String difficulty, // EASY, MEDIUM, HARD — validated against enum in the service layer

        @Min(value = 1, message = "Number of questions must be at least 1")
        @Max(value = 20, message = "Number of questions cannot exceed 20")
        int numberOfQuestions,

        @NotBlank(message = "Question type is required")
        String questionType, // MCQ or CASE_STUDY (CASE_STUDY ignores numberOfQuestions: always 1 case + 5 questions)

        String language // optional, defaults to "English" in service if blank
) {}