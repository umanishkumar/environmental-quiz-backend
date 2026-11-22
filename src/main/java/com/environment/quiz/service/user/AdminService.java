package com.environment.quiz.service.user;

import com.environment.quiz.dto.dashboard.AdminStatsResponse;
import com.environment.quiz.dto.dashboard.AdminUserResponse;
import com.environment.quiz.dto.dashboard.GlobalTopicStats;
import com.environment.quiz.entity.Topic;
import com.environment.quiz.entity.User;
import com.environment.quiz.exception.ResourceNotFoundException;
import com.environment.quiz.repository.*;
import com.environment.quiz.security.CurrentUserProvider;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Service
@RequiredArgsConstructor
public class AdminService {

    private final UserRepository userRepository;
    private final QuizRepository quizRepository;
    private final QuizAttemptRepository quizAttemptRepository;
    private final QuestionRepository questionRepository;
    private final TopicRepository topicRepository;
    private final CurrentUserProvider currentUserProvider;

    @Transactional(readOnly = true)
    public AdminStatsResponse getStats() {
        return new AdminStatsResponse(
                userRepository.count(),
                quizRepository.count(),
                quizAttemptRepository.count(),
                questionRepository.count()
        );
    }

    @Transactional(readOnly = true)
    public List<Topic> getAllTopics() {
        return topicRepository.findAll();
    }

    @Transactional
    public Topic createTopic(String name, String description) {
        if (topicRepository.existsByNameIgnoreCase(name)) {
            throw new IllegalArgumentException("Topic already exists: " + name);
        }
        Topic topic = Topic.builder().name(name).description(description).predefined(true).build();
        return topicRepository.save(topic);
    }

    @Transactional
    public void deleteTopic(Long topicId) {
        Topic topic = topicRepository.findById(topicId)
                .orElseThrow(() -> new ResourceNotFoundException("Topic not found with id: " + topicId));
        topicRepository.delete(topic);
    }

    @Transactional(readOnly = true)
    public List<AdminUserResponse> getAllUsers() {
        return userRepository.findAll().stream()
                .map(u -> new AdminUserResponse(
                        u.getId(),
                        u.getUsername(),
                        u.getEmail(),
                        u.getRole().name(),
                        u.getCreatedAt(),
                        quizAttemptRepository.countByUserId(u.getId()),
                        Optional.ofNullable(quizAttemptRepository.findAveragePercentageByUserId(u.getId())).orElse(0.0)
                ))
                .toList();
    }

    @Transactional
    public void deleteUser(Long userId) {
        User currentAdmin = currentUserProvider.getCurrentUser();
        if (currentAdmin.getId().equals(userId)) {
            throw new IllegalArgumentException("You cannot delete your own account while logged in as admin.");
        }

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found with id: " + userId));

        // Delete attempts/answers first (attempts reference both user and quiz),
        // then the user's own quizzes (cascades to questions/options),
        // then the user itself. Order matters to avoid FK constraint violations.
        quizAttemptRepository.deleteByUserId(userId);
        quizRepository.deleteByUserId(userId);
        userRepository.delete(user);
    }

    @Transactional(readOnly = true)
    public List<GlobalTopicStats> getGlobalTopicStats() {
        return quizAttemptRepository.findGlobalTopicStats();
    }
}