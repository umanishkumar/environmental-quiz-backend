package com.environment.quiz.dto.dashboard;

public record GlobalTopicStats(
        String topic,
        long totalAttempts,
        long uniqueUsers,
        double averagePercentage
) {}