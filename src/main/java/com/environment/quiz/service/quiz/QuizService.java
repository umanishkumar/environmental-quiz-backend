package com.environment.quiz.service.quiz;

import com.environment.quiz.dto.quiz.QuizResponse;
import com.environment.quiz.entity.*;
import com.environment.quiz.exception.ResourceNotFoundException;
import com.environment.quiz.mapper.QuizMapper;
import com.environment.quiz.repository.*;
import com.environment.quiz.security.CurrentUserProvider;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.environment.quiz.dto.quiz.QuizGenerationRequest;
import com.environment.quiz.dto.quiz.ai.AiCaseStudyResponse;
import com.environment.quiz.dto.quiz.ai.AiQuestionResponse;
import com.environment.quiz.dto.quiz.ai.GuardVerdict;
import com.environment.quiz.service.ai.EnvironmentGuardService;
import com.environment.quiz.service.document.DocumentTextExtractor;
import org.springframework.web.multipart.MultipartFile;
import com.environment.quiz.dto.quiz.ai.AiQuizResponse;
import com.environment.quiz.service.ai.QuizAIService;
import java.util.List;
import com.environment.quiz.entity.Quiz;

@Service
@RequiredArgsConstructor
public class QuizService {

    private final CurrentUserProvider currentUserProvider;
    private final QuizAIService quizAIService;
    private final QuizRepository quizRepository;
    private final TopicRepository topicRepository;
    private final UserRepository userRepository;
    private final QuizMapper quizMapper;
    private final EnvironmentGuardService environmentGuard;
    private final DocumentTextExtractor documentTextExtractor;

    /**
     * Manual quiz creation for testing persistence before AI is wired in (Phase 12).
     * Mirrors the shape AI generation will eventually produce.
     */
    @Transactional
    public QuizResponse createManualQuiz(String topicName,
                                         Quiz.Difficulty difficulty,
                                         Quiz.QuestionType questionType,
                                         String language,
                                         List<ManualQuestionInput> questionInputs) {

        User user = currentUserProvider.getCurrentUser();


        Topic topic = topicRepository.findByNameIgnoreCase(topicName)
                .orElseGet(() -> topicRepository.save(
                        Topic.builder().name(topicName).predefined(false).build()));

        Quiz quiz = Quiz.builder()
                .title(topicName + " Quiz")
                .user(user)
                .topic(topic)
                .difficulty(difficulty)
                .questionType(questionType)
                .language(language)
                .numberOfQuestions(questionInputs.size())
                .build();

        for (ManualQuestionInput qi : questionInputs) {
            Question question = Question.builder()
                    .quiz(quiz)
                    .questionText(qi.questionText())
                    .explanation(qi.explanation())
                    .hint(qi.hint())
                    .build();

            for (int i = 0; i < qi.options().size(); i++) {
                QuestionOption option = QuestionOption.builder()
                        .question(question)
                        .optionText(qi.options().get(i))
                        .isCorrect(i == qi.correctIndex())
                        .build();
                question.getOptions().add(option);
            }
            quiz.getQuestions().add(question);
        }

        Quiz saved = quizRepository.save(quiz);
        return quizMapper.toQuizResponse(saved);
    }

    @Transactional(readOnly = true)
    public QuizResponse getQuizById(Long id) {
        Quiz quiz = quizRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Quiz not found with id: " + id));
        return quizMapper.toQuizResponse(quiz);
    }

    @Transactional(readOnly = true)
    public List<QuizResponse> getAllQuizzes() {
        return quizRepository.findAll().stream()
                .map(quizMapper::toQuizResponse)
                .toList();
    }
    @Transactional
    public void deleteQuiz(Long id) {
        Quiz quiz = quizRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Quiz not found with id: " + id));
        quizRepository.delete(quiz);
    }

    public record ManualQuestionInput(
            String questionText,
            List<String> options,
            int correctIndex,
            String explanation,
            String hint
    ) {}
    @Transactional
    public QuizResponse generateAndSaveQuiz(QuizGenerationRequest request) {
        User user = currentUserProvider.getCurrentUser();

        Quiz.Difficulty difficulty = parseDifficulty(request.difficulty());
        boolean caseStudy = isCaseStudy(request.questionType());
        String language = resolveLanguage(request.language());
        String topicName = request.topic().trim();

        // Only environment-related topics may be generated (blocks random "Other" input).
        environmentGuard.verifyTopic(topicName);

        if (caseStudy) {
            AiCaseStudyResponse ai = quizAIService.generateCaseStudy(topicName, difficulty.name(), language);
            return persistQuiz(user, topicName, difficulty, language,
                    ai.title(), ai.caseStudy(), ai.questions());
        }

        parseQuestionType(request.questionType());
        AiQuizResponse ai = quizAIService.generateQuiz(
                topicName, difficulty.name(), request.numberOfQuestions(),
                Quiz.QuestionType.MCQ.name(), language);
        return persistQuiz(user, topicName, difficulty, language, ai.title(), null, ai.questions());
    }

    /** Upload a document -> verify it is environmental -> generate MCQs or a case study from it. */
    @Transactional
    public QuizResponse generateQuizFromDocument(MultipartFile file, String difficultyText,
                                                 int numberOfQuestions, String questionTypeText,
                                                 String languageText) {
        User user = currentUserProvider.getCurrentUser();

        Quiz.Difficulty difficulty = parseDifficulty(difficultyText);
        boolean caseStudy = isCaseStudy(questionTypeText);
        if (!caseStudy) {
            parseQuestionType(questionTypeText);
            if (numberOfQuestions < 1 || numberOfQuestions > 20) {
                throw new IllegalArgumentException("Number of questions must be between 1 and 20.");
            }
        }
        String language = resolveLanguage(languageText);

        String text = documentTextExtractor.extract(file);
        GuardVerdict verdict = environmentGuard.verifyDocument(text);

        String topicName = truncate(
                verdict.topicLabel() != null && !verdict.topicLabel().isBlank()
                        ? verdict.topicLabel().trim()
                        : fileNameWithoutExtension(file.getOriginalFilename()),
                100);

        if (caseStudy) {
            AiCaseStudyResponse ai = quizAIService.generateCaseStudyFromDocument(
                    topicName, text, difficulty.name(), language);
            return persistQuiz(user, topicName, difficulty, language,
                    ai.title(), ai.caseStudy(), ai.questions());
        }

        AiQuizResponse ai = quizAIService.generateQuizFromDocument(
                topicName, text, difficulty.name(), numberOfQuestions, language);
        return persistQuiz(user, topicName, difficulty, language, ai.title(), null, ai.questions());
    }

    /** Builds and saves the Quiz entity (shared by topic, document and case-study generation). */
    private QuizResponse persistQuiz(User user, String topicName, Quiz.Difficulty difficulty,
                                     String language, String aiTitle, String caseStudyText,
                                     List<AiQuestionResponse> aiQuestions) {

        Topic topic = topicRepository.findByNameIgnoreCase(topicName)
                .orElseGet(() -> topicRepository.save(
                        Topic.builder().name(topicName).predefined(false).build()));

        Quiz quiz = Quiz.builder()
                .title(truncate(aiTitle != null && !aiTitle.isBlank() ? aiTitle : topicName + " Quiz", 150))
                .user(user)
                .topic(topic)
                .difficulty(difficulty)
                .questionType(Quiz.QuestionType.MCQ) // case-study quizzes are MCQs linked to one case
                .language(language)
                .numberOfQuestions(aiQuestions.size())
                .caseStudy(caseStudyText)
                .build();

        for (AiQuestionResponse aiQuestion : aiQuestions) {
            Question question = Question.builder()
                    .quiz(quiz)
                    .questionText(aiQuestion.question())
                    .explanation(aiQuestion.explanation())
                    .hint(aiQuestion.hint())
                    .build();

            for (String optionText : aiQuestion.options()) {
                boolean isCorrect = optionText.trim().equalsIgnoreCase(aiQuestion.correctAnswer().trim());
                QuestionOption option = QuestionOption.builder()
                        .question(question)
                        .optionText(optionText)
                        .isCorrect(isCorrect)
                        .build();
                question.getOptions().add(option);
            }

            quiz.getQuestions().add(question);
        }

        Quiz saved = quizRepository.save(quiz);
        return quizMapper.toQuizResponse(saved);
    }

    /** CASE_STUDY is the new mode; CASE_BASED is the old name and now maps to the same thing. */
    private boolean isCaseStudy(String questionType) {
        if (questionType == null) return false;
        String t = questionType.trim();
        return t.equalsIgnoreCase("CASE_STUDY") || t.equalsIgnoreCase("CASE_BASED");
    }

    private String resolveLanguage(String language) {
        return (language == null || language.isBlank()) ? "English" : language;
    }

    private String truncate(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max).trim();
    }

    private String fileNameWithoutExtension(String name) {
        if (name == null || name.isBlank()) return "Uploaded Document";
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private Quiz.Difficulty parseDifficulty(String difficulty) {
        try {
            return Quiz.Difficulty.valueOf(difficulty.toUpperCase());
        } catch (IllegalArgumentException | NullPointerException ex) {
            throw new IllegalArgumentException("Invalid difficulty: " + difficulty + ". Must be EASY, MEDIUM, or HARD.");
        }
    }

    private Quiz.QuestionType parseQuestionType(String questionType) {
        try {
            return Quiz.QuestionType.valueOf(questionType.toUpperCase());
        } catch (IllegalArgumentException | NullPointerException ex) {
            throw new IllegalArgumentException("Invalid question type: " + questionType + ". Must be MCQ or CASE_STUDY.");
        }
    }
    @Transactional
    public QuizResponse regenerateQuestion(Long quizId, Long questionId) {
        User user = currentUserProvider.getCurrentUser();

        Quiz quiz = quizRepository.findById(quizId)
                .orElseThrow(() -> new ResourceNotFoundException("Quiz not found with id: " + quizId));

        if (!quiz.getUser().getId().equals(user.getId())) {
            throw new ResourceNotFoundException("Quiz not found with id: " + quizId);
        }

        if (quiz.getCaseStudy() != null) {
            throw new IllegalArgumentException(
                    "Single-question regeneration is not supported for case-study quizzes. Regenerate the whole quiz instead.");
        }

        Question questionToReplace = quiz.getQuestions().stream()
                .filter(q -> q.getId().equals(questionId))
                .findFirst()
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Question " + questionId + " not found in quiz " + quizId));

        List<String> existingQuestionTexts = quiz.getQuestions().stream()
                .filter(q -> !q.getId().equals(questionId))
                .map(Question::getQuestionText)
                .toList();

        var aiQuestion = quizAIService.regenerateSingleQuestion(
                quiz.getTopic().getName(),
                quiz.getDifficulty().name(),
                quiz.getQuestionType().name(),
                quiz.getLanguage(),
                existingQuestionTexts
        );

        // Replace the old question's content in place rather than swapping entity
        // identity — keeps the same Question row/id, simpler for any existing
        // UserAnswer rows that may already reference it.
        questionToReplace.setQuestionText(aiQuestion.question());
        questionToReplace.setExplanation(aiQuestion.explanation());
        questionToReplace.setHint(aiQuestion.hint());
        questionToReplace.getOptions().clear();

        for (String optionText : aiQuestion.options()) {
            boolean isCorrect = optionText.trim().equalsIgnoreCase(aiQuestion.correctAnswer().trim());
            QuestionOption option = QuestionOption.builder()
                    .question(questionToReplace)
                    .optionText(optionText)
                    .isCorrect(isCorrect)
                    .build();
            questionToReplace.getOptions().add(option);
        }

        Quiz saved = quizRepository.save(quiz);
        return quizMapper.toQuizResponse(saved);
    }
    @Transactional
    public QuizResponse regenerateQuiz(Long quizId) {
        User user = currentUserProvider.getCurrentUser();

        Quiz existingQuiz = quizRepository.findById(quizId)
                .orElseThrow(() -> new ResourceNotFoundException("Quiz not found with id: " + quizId));

        if (!existingQuiz.getUser().getId().equals(user.getId())) {
            throw new ResourceNotFoundException("Quiz not found with id: " + quizId);
        }

        QuizGenerationRequest request = new QuizGenerationRequest(
                existingQuiz.getTopic().getName(),
                existingQuiz.getDifficulty().name(),
                existingQuiz.getNumberOfQuestions(),
                existingQuiz.getCaseStudy() != null ? "CASE_STUDY" : existingQuiz.getQuestionType().name(),
                existingQuiz.getLanguage()
        );

        return generateAndSaveQuiz(request);
    }
}