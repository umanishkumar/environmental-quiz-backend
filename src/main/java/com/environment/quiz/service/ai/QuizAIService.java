package com.environment.quiz.service.ai;

import com.environment.quiz.dto.quiz.ai.AiCaseStudyResponse;
import com.environment.quiz.dto.quiz.ai.AiQuestionResponse;
import com.environment.quiz.dto.quiz.ai.AiQuizResponse;
import com.environment.quiz.dto.quiz.ai.AiSingleQuestionResponse;
import com.environment.quiz.exception.InvalidAiOutputException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.IntFunction;
import java.util.function.Supplier;

@Service
@RequiredArgsConstructor
@Slf4j
public class QuizAIService {

    private static final int MAX_ATTEMPTS = 3;

    /** Max questions requested per model call. Keeps each response well under the output token limit. */
    private static final int BATCH_SIZE = 5;

    /** A case study always comes with exactly this many linked questions. */
    public static final int CASE_STUDY_QUESTION_COUNT = 5;
    private static final int MAX_CASE_STUDY_CHARS = 5000;

    /**
     * Safety limits so a runaway/oversized AI answer is retried instead of failing the DB insert.
     * They are deliberately within the old column sizes (500/1000/300/300). After you widen the
     * columns (widen_columns.sql) you may raise them.
     */
    private static final int MAX_QUESTION_CHARS = 450;
    private static final int MAX_EXPLANATION_CHARS = 900;
    private static final int MAX_HINT_CHARS = 280;
    private static final int MAX_OPTION_CHARS = 280;

    private final ChatClient chatClient;
    private final PromptService promptService;
    private final AiQuizValidator aiQuizValidator;
    private final EnvironmentalKnowledgeRetriever knowledgeRetriever;

    public AiQuizResponse generateQuiz(String topic, String difficulty, int numberOfQuestions,
                                       String questionType, String language) {

        // RAG context is fetched once and reused for every batch.
        String retrievedContext = knowledgeRetriever.retrieveContext(topic);

        return generateInBatches(topic, difficulty, numberOfQuestions,
                promptService.buildSystemPrompt(),
                batchCount -> promptService.buildUserPrompt(
                        topic, difficulty, batchCount, questionType, language, retrievedContext),
                !retrievedContext.isBlank());
    }

    /** MCQs generated only from the text of an uploaded (already verified) document. */
    public AiQuizResponse generateQuizFromDocument(String topicLabel, String documentText, String difficulty,
                                                   int numberOfQuestions, String language) {
        return generateInBatches(topicLabel, difficulty, numberOfQuestions,
                promptService.buildDocumentSystemPrompt(),
                batchCount -> promptService.buildDocumentUserPrompt(
                        documentText, difficulty, batchCount, language),
                true);
    }

    /** One long case study + CASE_STUDY_QUESTION_COUNT linked MCQs, from a topic. */
    public AiCaseStudyResponse generateCaseStudy(String topic, String difficulty, String language) {
        String retrievedContext = knowledgeRetriever.retrieveContext(topic);
        String userPrompt = promptService.buildCaseStudyUserPrompt(
                topic, null, difficulty, CASE_STUDY_QUESTION_COUNT, language, retrievedContext);
        return runCaseStudy(topic, promptService.buildSystemPrompt(), userPrompt);
    }

    /** One long case study + CASE_STUDY_QUESTION_COUNT linked MCQs, from a verified document. */
    public AiCaseStudyResponse generateCaseStudyFromDocument(String topicLabel, String documentText,
                                                             String difficulty, String language) {
        String userPrompt = promptService.buildCaseStudyUserPrompt(
                topicLabel, documentText, difficulty, CASE_STUDY_QUESTION_COUNT, language, null);
        return runCaseStudy(topicLabel, promptService.buildDocumentSystemPrompt(), userPrompt);
    }

    private AiCaseStudyResponse runCaseStudy(String topic, String systemPrompt, String userPrompt) {
        long start = System.currentTimeMillis();
        AiCaseStudyResponse result = callWithRetry("case study", topic, () -> {
            AiCaseStudyResponse r = chatClient.prompt()
                    .system(systemPrompt)
                    .user(userPrompt)
                    .call()
                    .entity(AiCaseStudyResponse.class);
            aiQuizValidator.validateCaseStudy(r, CASE_STUDY_QUESTION_COUNT);
            checkFieldLengths(new AiQuizResponse(r.title(), r.topic(), null, r.questions()));
            requireMax("case study", r.caseStudy(), MAX_CASE_STUDY_CHARS);
            return r;
        });
        log.info("Case study generated in {} ms for topic '{}'", System.currentTimeMillis() - start, topic);
        return result;
    }

    /** Shared batch loop: asks for questions in small batches and drops repeats across batches. */
    private AiQuizResponse generateInBatches(String topic, String difficulty, int numberOfQuestions,
                                             String systemPrompt, IntFunction<String> promptForBatch,
                                             boolean groundedContextUsed) {

        List<AiQuestionResponse> allQuestions = new ArrayList<>();
        String title = null;
        String quizTopic = topic;
        String quizDifficulty = difficulty;

        // Questions already accepted (normalized), used to drop repeats across batches.
        Set<String> seen = new HashSet<>();
        int maxCalls = (int) Math.ceil(numberOfQuestions / (double) BATCH_SIZE) + 3;
        int calls = 0;

        while (allQuestions.size() < numberOfQuestions) {
            if (++calls > maxCalls) {
                throw new InvalidAiOutputException("AI could not produce enough unique questions for topic '"
                        + topic + "' (" + allQuestions.size() + "/" + numberOfQuestions + ")");
            }

            int remaining = numberOfQuestions - allQuestions.size();
            int batchCount = Math.min(BATCH_SIZE, remaining);

            String userPrompt = promptForBatch.apply(batchCount);

            // Ask the model not to repeat questions from earlier batches.
            if (!allQuestions.isEmpty()) {
                userPrompt += "\n\nDo NOT repeat or rephrase any of these already generated questions:\n"
                        + buildExistingList(allQuestions);
            }

            final String finalUserPrompt = userPrompt;
            long start = System.currentTimeMillis();

            AiQuizResponse batch = callWithRetry(
                    "quiz batch (" + batchCount + " questions)", topic,
                    () -> {
                        AiQuizResponse r = chatClient.prompt()
                                .system(systemPrompt)
                                .user(finalUserPrompt)
                                .call()
                                .entity(AiQuizResponse.class);
                        aiQuizValidator.validate(r, batchCount);
                        checkFieldLengths(r);
                        return r;
                    });

            if (title == null) {
                title = batch.title();
                if (batch.topic() != null) quizTopic = batch.topic();
                if (batch.difficulty() != null) quizDifficulty = batch.difficulty();
            }

            int skipped = 0;
            for (AiQuestionResponse q : batch.questions()) {
                if (allQuestions.size() >= numberOfQuestions) break;
                if (seen.add(normalize(q.question()))) {
                    allQuestions.add(q);
                } else {
                    skipped++;
                }
            }

            log.info("Batch of {} done in {} ms for topic '{}' ({}/{} questions, {} duplicate(s) skipped, grounded context used: {})",
                    batchCount, System.currentTimeMillis() - start, topic,
                    allQuestions.size(), numberOfQuestions, skipped, groundedContextUsed);
        }

        AiQuizResponse merged = new AiQuizResponse(title, quizTopic, quizDifficulty, allQuestions);
        aiQuizValidator.validate(merged, numberOfQuestions);
        return merged;
    }

    public AiSingleQuestionResponse regenerateSingleQuestion(String topic, String difficulty,
                                                             String questionType, String language,
                                                             List<String> existingQuestionTexts) {

        String retrievedContext = knowledgeRetriever.retrieveContext(topic);
        String systemPrompt = promptService.buildSystemPrompt();
        String userPrompt = promptService.buildSingleQuestionPrompt(
                topic, difficulty, questionType, language, existingQuestionTexts, retrievedContext);

        return callWithRetry("single question", topic, () -> {
            AiSingleQuestionResponse r = chatClient.prompt()
                    .system(systemPrompt)
                    .user(userPrompt)
                    .call()
                    .entity(AiSingleQuestionResponse.class);
            aiQuizValidator.validateSingleQuestionPublic(r);
            return r;
        });
    }

    /**
     * Runs the model call up to MAX_ATTEMPTS times. Retries on validation failures AND on
     * JSON parse / truncation failures. Provider errors (401, 429 no credits, etc.) are NOT
     * retried and propagate immediately.
     */
    private <T> T callWithRetry(String what, String topic, Supplier<T> call) {
        InvalidAiOutputException lastFailure = null;

        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                return call.get();
            } catch (InvalidAiOutputException ex) {
                lastFailure = ex;
                log.warn("Attempt {}/{} for {} failed validation (topic '{}'): {}",
                        attempt, MAX_ATTEMPTS, what, topic, ex.getMessage());
            } catch (RuntimeException ex) {
                if (!isJsonParseFailure(ex)) {
                    throw ex; // provider/network error: don't burn retries
                }
                lastFailure = new InvalidAiOutputException("Unparseable or truncated AI response: " + ex.getMessage());
                log.warn("Attempt {}/{} for {} returned unparseable JSON (topic '{}'): {}",
                        attempt, MAX_ATTEMPTS, what, topic, ex.getMessage());
            }
        }

        log.error("AI generation of {} failed after {} attempts for topic '{}'", what, MAX_ATTEMPTS, topic);
        throw new InvalidAiOutputException(
                "AI failed to generate a valid " + what + " after " + MAX_ATTEMPTS + " attempts. Last error: "
                        + (lastFailure != null ? lastFailure.getMessage() : "unknown"));
    }

    /** Works with both Jackson 2 (com.fasterxml.jackson) and Jackson 3 (tools.jackson). */
    private boolean isJsonParseFailure(Throwable t) {
        for (Throwable c = t; c != null; c = c.getCause()) {
            String name = c.getClass().getName();
            if (name.startsWith("tools.jackson.") || name.startsWith("com.fasterxml.jackson.")) {
                return true;
            }
            if (c.getCause() == c) break;
        }
        return false;
    }

    private void checkFieldLengths(AiQuizResponse r) {
        if (r == null || r.questions() == null) return;
        for (AiQuestionResponse q : r.questions()) {
            requireMax("question", q.question(), MAX_QUESTION_CHARS);
            requireMax("explanation", q.explanation(), MAX_EXPLANATION_CHARS);
            requireMax("hint", q.hint(), MAX_HINT_CHARS);
            if (q.options() != null) {
                for (String option : q.options()) {
                    requireMax("option", option, MAX_OPTION_CHARS);
                }
            }
        }
    }

    private void requireMax(String field, String value, int max) {
        if (value != null && value.length() > max) {
            throw new InvalidAiOutputException(
                    "AI " + field + " too long (" + value.length() + " chars, max " + max + ")");
        }
    }

    /** Lowercase and strip everything except letters/digits so trivial wording/punctuation changes still match. */
    private String normalize(String text) {
        if (text == null) return "";
        return text.toLowerCase().replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }

    private String buildExistingList(List<AiQuestionResponse> questions) {
        StringBuilder sb = new StringBuilder();
        for (AiQuestionResponse q : questions) {
            sb.append("- ").append(q.question()).append("\n");
        }
        return sb.toString();
    }
}