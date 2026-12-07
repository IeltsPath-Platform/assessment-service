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

    /**
     * Whether the key is one of the learner's own recordings of an exam taken here ({@code speaking/{userId}/…}), which an
     * examiner hears when asked to grade a mock exam's Speaking.
     */
    public static boolean isExamRecordingOwnedBy(String key, UUID userId) {
        if (key == null || userId == null) return false;
        try {
            ObjectKeys.requireOwnedBy(key, "speaking", userId);
            return true;
        } catch (InvalidObjectKeyException notOwned) {
            return false;
        }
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
