package com.environment.quiz.dto.quiz.ai;

import java.util.List;

/** One long case study plus the MCQs that are all based on that single case. */
public record AiCaseStudyResponse(
        String title,
        String topic,
        String caseStudy,
        List<AiQuestionResponse> questions
) {}