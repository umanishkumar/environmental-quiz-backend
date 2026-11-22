package com.environment.quiz.service.ai;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.reader.tika.TikaDocumentReader;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Component
@RequiredArgsConstructor
@Slf4j
public class EnvironmentalKnowledgeLoader implements ApplicationRunner {

    private static final String[] LOCATIONS = {
            "classpath:rag/*.md",
            "classpath:rag/*.txt",
            "file:./knowledge/**/*.md",
            "file:./knowledge/**/*.txt",
            "file:./knowledge/**/*.pdf"
    };
    private static final int BATCH_SIZE = 50;

    @Value("${app.rag.store-file:./knowledge/vector-store.json}")
    private String storeFile;

    private final VectorStore vectorStore;
    private final TokenTextSplitter splitter = TokenTextSplitter.builder().build();

    @Override
    public void run(ApplicationArguments args) {
        File store = new File(storeFile);

        // Reuse the saved index if it exists. Delete the file to force a rebuild.
        if (store.exists() && vectorStore instanceof SimpleVectorStore simple) {
            simple.load(store);
            log.info("Loaded saved knowledge index from {}", store);
            return;
        }

        List<Document> documents = new ArrayList<>();
        int files = 0;
        PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();

        for (String location : LOCATIONS) {
            Resource[] found;
            try {
                found = resolver.getResources(location);
            } catch (IOException ex) {
                continue;
            }
            for (Resource resource : found) {
                if (!resource.exists() || !resource.isReadable()) continue;
                List<Document> chunks = readResource(resource);
                if (!chunks.isEmpty()) {
                    documents.addAll(chunks);
                    files++;
                }
            }
        }

        if (documents.isEmpty()) {
            log.warn("No knowledge files found. Quiz generation will run without grounding context.");
            return;
        }

        try {
            for (int i = 0; i < documents.size(); i += BATCH_SIZE) {
                vectorStore.add(documents.subList(i, Math.min(i + BATCH_SIZE, documents.size())));
            }
            log.info("Indexed {} chunks from {} files for RAG.", documents.size(), files);

            if (vectorStore instanceof SimpleVectorStore simple) {
                File parent = store.getParentFile();
                if (parent != null) parent.mkdirs();
                simple.save(store);
                log.info("Saved knowledge index to {}", store);
            }
        } catch (Exception ex) {
            log.error("Failed to embed the knowledge base. Quiz generation will continue without grounding. "
                    + "Cause: {}", ex.getMessage());
        }
    }

    private List<Document> readResource(Resource resource) {
        String name = resource.getFilename() == null ? "unknown" : resource.getFilename();
        try {
            return name.toLowerCase().endsWith(".md") ? splitMarkdown(resource, name) : splitPlain(resource, name);
        } catch (Exception ex) {
            log.warn("Skipped {}: {}", name, ex.getMessage());
            return List.of();
        }
    }

    /** One chunk per "## Heading" section, tagged with its topic and source file. */
    private List<Document> splitMarkdown(Resource resource, String source) throws IOException {
        List<Document> docs = new ArrayList<>();
        StringBuilder body = new StringBuilder();
        String topic = null;

        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(resource.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("## ")) {
                    flush(docs, topic, body, source);
                    topic = line.substring(3).trim();
                    body = new StringBuilder();
                } else {
                    body.append(line).append("\n");
                }
            }
            flush(docs, topic, body, source);
        }
        return docs;
    }

    private void flush(List<Document> docs, String topic, StringBuilder body, String source) {
        if (topic == null || body.toString().isBlank()) return;
        docs.add(new Document(topic + ": " + body.toString().trim(), Map.of("topic", topic, "source", source)));
    }

    /** PDFs and text files: extract the text, then split into token-sized chunks. */
    private List<Document> splitPlain(Resource resource, String source) {
        String text = new TikaDocumentReader(resource).get().stream()
                .map(Document::getText)
                .collect(Collectors.joining("\n"))
                .trim();
        if (text.length() < 200) return List.of();

        return splitter.apply(List.of(new Document(text))).stream()
                .map(chunk -> new Document(chunk.getText(), Map.of("source", source)))
                .toList();
    }
}