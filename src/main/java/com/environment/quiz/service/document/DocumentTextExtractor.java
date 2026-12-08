package com.environment.quiz.service.document;

import org.springframework.ai.document.Document;
import org.springframework.ai.reader.tika.TikaDocumentReader;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** Turns an uploaded PDF / DOCX / TXT / MD file into clean, length-limited plain text. */
@Component
public class DocumentTextExtractor {

    private static final Set<String> ALLOWED_EXTENSIONS = Set.of("pdf", "docx", "txt", "md");
    private static final int MIN_CHARS = 200;

    @Value("${app.document.max-chars:12000}")
    private int maxChars;

    public String extract(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Please upload a document.");
        }

        String name = file.getOriginalFilename() == null ? "" : file.getOriginalFilename();
        String ext = name.contains(".")
                ? name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT)
                : "";
        if (!ALLOWED_EXTENSIONS.contains(ext)) {
            throw new IllegalArgumentException("Only PDF, DOCX, TXT or MD files are supported.");
        }

        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new IllegalArgumentException("Could not read the uploaded file.");
        }

        String text;
        try {
            text = new TikaDocumentReader(new ByteArrayResource(bytes)).get().stream()
                    .map(Document::getText)
                    .filter(Objects::nonNull)
                    .collect(Collectors.joining("\n"));
        } catch (Exception e) {
            throw new IllegalArgumentException(
                    "Could not read text from this file. It may be corrupted or password-protected.");
        }

        text = text.replaceAll("\\s+", " ").trim();
        if (text.length() < MIN_CHARS) {
            throw new IllegalArgumentException(
                    "The document has too little readable text (scanned/image-only PDFs are not supported).");
        }
        return text.length() > maxChars ? text.substring(0, maxChars) : text;
    }
}