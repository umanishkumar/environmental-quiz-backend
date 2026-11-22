package com.environment.quiz.dto.dashboard;

import java.time.LocalDateTime;

public record AdminUserResponse(
        Long id,
        String username,
        String email,
        String role,
        LocalDateTime createdAt,
        long quizzesAttempted,
        double averagePercentage
) {}