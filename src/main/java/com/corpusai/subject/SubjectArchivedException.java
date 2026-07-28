package com.corpusai.subject;

public class SubjectArchivedException extends RuntimeException {

    public SubjectArchivedException(String subjectId, String displayName) {
        super("An archived subject already holds this slug: " + subjectId + " (" + displayName + ")");
    }
}
