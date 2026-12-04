package com.ieltspath.assessment.application.service;

import com.ieltspath.commonstorage.key.ObjectKeys;

import java.util.UUID;

/**
 * Where an examiner's recorded model answer lives in the speaking bucket: {@code model-answer/{examinerId}/{uuid}.{ext}}. The key
 * is later signed for the learner, so a key written into a review is accepted only when it is one this examiner uploaded.
 */
public final class ModelAnswerKeys {
    public static final String PREFIX = "model-answer";

    private ModelAnswerKeys() {
    }

    public static boolean isOwnedBy(String key, UUID examinerId) {
        return ObjectKeys.isOwnedBy(key, PREFIX, examinerId);
    }

    /** A key under the model-answer folder, whoever uploaded it; the examiner's own check happened when the review was finished. */
    public static boolean isModelAnswerKey(String key) {
        if (key == null || !key.startsWith(PREFIX + "/")) return false;
        try {
            ObjectKeys.requireSafe(key);
            return true;
        } catch (com.ieltspath.commonstorage.key.InvalidObjectKeyException unsafe) {
            return false;
        }
    }
}
