package com.sean.code_review.security;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;
import org.springframework.stereotype.Component;

/** Locks a text column on its way into the database and opens it on the way out. */
public abstract class LockedText implements AttributeConverter<String, String> {

    private final DataCipher cipher;
    private final String place;

    protected LockedText(DataCipher cipher, String place) {
        this.cipher = cipher;
        this.place = place;
    }

    @Override
    public String convertToDatabaseColumn(String text) {
        return cipher.lock(text, place);
    }

    @Override
    public String convertToEntityAttribute(String stored) {
        return cipher.open(stored, place);
    }

    @Component
    @Converter
    public static class Summary extends LockedText {
        public Summary(DataCipher cipher) {
            super(cipher, "reviews.summary");
        }
    }

    @Component
    @Converter
    public static class Comment extends LockedText {
        public Comment(DataCipher cipher) {
            super(cipher, "review_comments.comment");
        }
    }

    @Component
    @Converter
    public static class Suggestion extends LockedText {
        public Suggestion(DataCipher cipher) {
            super(cipher, "review_comments.suggestion");
        }
    }
}
