package com.environment.quiz.service.ai;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class EnvironmentalKnowledgeRetriever {

    private static final int TOP_K = 4;
    private static final double SIMILARITY_THRESHOLD = 0.45;

    private final VectorStore vectorStore;

    /** Returns grounding text for the topic, or "" if nothing relevant is found. Never throws. */
    public String retrieveContext(String topic) {
        try {
            List<Document> results = vectorStore.similaritySearch(
                    SearchRequest.builder()
                            .query("Facts about " + topic)
                            .topK(TOP_K)
                            .similarityThreshold(SIMILARITY_THRESHOLD)
                            .build());

            if (results == null || results.isEmpty()) {
                log.info("No RAG context found for topic '{}'", topic);
                return "";
            }

            log.info("RAG found {} chunks for topic '{}'", results.size(), topic);
            return results.stream()
                    .map(d -> "[Source: " + d.getMetadata().getOrDefault("source", "knowledge base") + "]\n"
                            + d.getText())
                    .collect(Collectors.joining("\n\n"));

        } catch (Exception ex) {
            log.warn("RAG retrieval failed for topic '{}': {}", topic, ex.getMessage());
            return "";
        }
    }
}