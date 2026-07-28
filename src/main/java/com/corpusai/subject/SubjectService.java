package com.corpusai.subject;

import com.corpusai.ingestion.StorageProperties;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

@Service
public class SubjectService {

    private static final String DEFAULT_TEMPLATE_PATH = "prompts/default-tutor-template.txt";
    private static final String INVARIANT_RULES_PATH = "prompts/invariant-rules.txt";

    private final SubjectRepository subjectRepository;
    private final StorageProperties storageProperties;
    private final String defaultPromptTemplate;
    private final String invariantRules;

    public SubjectService(SubjectRepository subjectRepository, StorageProperties storageProperties) {
        this.subjectRepository = subjectRepository;
        this.storageProperties = storageProperties;
        this.defaultPromptTemplate = loadTemplate(DEFAULT_TEMPLATE_PATH);
        this.invariantRules = loadTemplate(INVARIANT_RULES_PATH);
    }

    public List<Subject> listActive() {
        return subjectRepository.findAllByArchivedFalseOrderByCreatedAtAsc();
    }

    public List<Subject> listAllIncludingArchived() {
        return subjectRepository.findAllByOrderByCreatedAtAsc();
    }

    public Subject findById(String subjectId) {
        return subjectRepository.findById(subjectId)
                .orElseThrow(() -> new SubjectNotFoundException(subjectId));
    }

    public Subject create(String displayName, String displayNameSr, String systemPrompt) {
        String slug = SlugGenerator.slugify(displayName);
        // An archived subject still owns its slug, so the name is taken either way. The two cases
        // are told apart because only one of them has a way out: restore the subject.
        Subject existing = subjectRepository.findById(slug).orElse(null);
        if (existing != null) {
            if (existing.isArchived()) {
                throw new SubjectArchivedException(slug, existing.getDisplayName());
            }
            throw new DuplicateSubjectNameException(displayName);
        }

        Subject subject = new Subject(slug, displayName, displayNameSr, systemPrompt);
        subjectRepository.save(subject);
        createStorageDirectory(slug);
        return subject;
    }

    public Subject update(String subjectId, String displayName, String displayNameSr, String systemPrompt) {
        Subject subject = findById(subjectId);
        subject.updateDetails(displayName, displayNameSr, systemPrompt);
        return subjectRepository.save(subject);
    }

    public void archive(String subjectId) {
        Subject subject = findById(subjectId);
        subject.archive();
        subjectRepository.save(subject);
    }

    public void restore(String subjectId) {
        Subject subject = findById(subjectId);
        subject.restore();
        subjectRepository.save(subject);
        // Archiving leaves the folder alone, but it may have been cleared off disk in the meantime
        // and uploads would fail without it.
        createStorageDirectory(subjectId);
    }

    private void createStorageDirectory(String subjectId) {
        try {
            Files.createDirectories(Path.of(storageProperties.root()).resolve(subjectId));
        } catch (IOException ex) {
            throw new UncheckedIOException("Could not create storage directory for subject: " + subjectId, ex);
        }
    }

    // The subject-scoped half of the system prompt: an overridable persona followed by the retrieval
    // rules. Only the persona is editable from the admin console - the rules are appended afterwards,
    // so a custom prompt can change the tutor's voice but cannot drop the grounding guarantee.
    // ChatService appends the session-scoped language line on top of what this returns.
    public String systemPromptFor(Subject subject) {
        return persona(subject) + "\n\n" + invariantRules;
    }

    private String persona(Subject subject) {
        String overridePrompt = subject.getSystemPrompt();
        if(overridePrompt != null && !overridePrompt.isBlank()) {
            return overridePrompt;
        }
        return defaultPromptTemplate.replace("{{subjectName}}", subject.getDisplayName());
    }

    private String loadTemplate(String path) {
        try{
            return new ClassPathResource(path).getContentAsString(StandardCharsets.UTF_8).trim();
        } catch (IOException ex) {
            throw new IllegalStateException("Could not load prompt template: " + path, ex);
        }
    }
}
