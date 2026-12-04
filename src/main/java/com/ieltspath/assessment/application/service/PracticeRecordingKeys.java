package com.ieltspath.assessment.application.service;

import com.ieltspath.commonstorage.key.InvalidObjectKeyException;
import com.ieltspath.commonstorage.key.ObjectKeys;

import java.util.Locale;
import java.util.UUID;

/**
 * Where Learning keeps the recordings of a Speaking practice answer in the speaking bucket:
 * {@code practice/{userId}/…}. An examiner is later given a signed URL for such a key, so a key is accepted only when it is
 * a safe object key inside the learner's own folder.
 */
public final class PracticeRecordingKeys {
    public static final String ROOT = "practice";

    private PracticeRecordingKeys() {
    }

    public static boolean isOwnedBy(String key, UUID userId) {
        if (key == null || userId == null) return false;
        try {
            ObjectKeys.requireSafe(key);
        } catch (InvalidObjectKeyException unsafe) {
            return false;
        }
        return key.startsWith(ROOT + "/" + userId.toString().toLowerCase(Locale.ROOT) + "/");
    }
}
