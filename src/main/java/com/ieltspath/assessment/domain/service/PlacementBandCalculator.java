package com.ieltspath.assessment.domain.service;

import com.ieltspath.assessment.domain.vo.PlacementPool;
import com.ieltspath.assessment.domain.vo.Skill;

import java.util.Collection;

/**
 * Turns placement results into IELTS-style bands: Listening and Reading through the usual 40-question conversion
 * tables, or within the range of an easier pool, then the mean of all skills.
 */
public final class PlacementBandCalculator {
    private static final int FULL_TEST_QUESTIONS = 40;
    /** Bands from 9.0 down to 1.0 in steps of 0.5; the entry at the same index of a table is the fewest correct answers (of 40) that earns it. */
    private static final double[] BANDS = {9.0, 8.5, 8.0, 7.5, 7.0, 6.5, 6.0, 5.5, 5.0, 4.5, 4.0, 3.5, 3.0, 2.5, 2.0, 1.5, 1.0};
    private static final int[] LISTENING_MIN_CORRECT = {39, 37, 35, 32, 30, 26, 23, 18, 16, 13, 10, 8, 6, 4, 3, 2, 1};
    private static final int[] READING_MIN_CORRECT = {39, 37, 35, 33, 30, 27, 23, 19, 15, 13, 10, 8, 6, 4, 3, 2, 1};

    private PlacementBandCalculator() {
    }

    /**
     * Band of Listening or Reading. The score is scaled to a 40-question test, so a shorter test converts the same way;
     * answering nothing correctly is band 0 and any correct answer earns at least band 1.
     */
    public static double bandForCorrect(Skill skill, int correct, int total) {
        if (skill != Skill.LISTENING && skill != Skill.READING) {
            throw new IllegalArgumentException("Chỉ kỹ năng Listening và Reading được quy đổi từ số câu trả lời đúng.");
        }
        if (correct <= 0 || total <= 0) {
            return 0.0;
        }
        int scaled = Math.max(1, (int) Math.round(Math.min(correct, total) * (double) FULL_TEST_QUESTIONS / total));
        int[] minCorrect = skill == Skill.LISTENING ? LISTENING_MIN_CORRECT : READING_MIN_CORRECT;
        for (int i = 0; i < minCorrect.length; i++) {
            if (scaled >= minCorrect[i]) {
                return BANDS[i];
            }
        }
        return 0.0;
    }

    /**
     * Band of Listening or Reading on an exam of the given pool. The easier pools cannot show more than their ceiling,
     * so their share of correct answers is spread over 0 to the ceiling (all correct on the 0-3 pool is 3.0, half is
     * 1.5), with no floor. The 5-9 pool and an attempt without a pool use the 40-question tables.
     */
    public static double bandForCorrect(Skill skill, int correct, int total, PlacementPool pool) {
        if (pool == null || pool == PlacementPool.BAND_5_9) return bandForCorrect(skill, correct, total);
        if (skill != Skill.LISTENING && skill != Skill.READING) {
            throw new IllegalArgumentException("Chỉ kỹ năng Listening và Reading được quy đổi từ số câu trả lời đúng.");
        }
        if (correct <= 0 || total <= 0) return 0.0;
        return roundToHalf(pool.ceiling() * Math.min(correct, total) / total);
    }

    /**
     * A band graded against the IELTS descriptors (Writing, Speaking) keeps its value up to the ceiling of the pool;
     * the exam cannot show more than that. An attempt without a pool is not limited.
     */
    public static double withinPool(double band, PlacementPool pool) {
        return pool == null ? band : Math.min(band, pool.ceiling());
    }

    /** True when the band is at the most the pool can show, so the learner may be above it. Never on the 5-9 pool. */
    public static boolean atCeiling(double band, PlacementPool pool) {
        return pool != null && pool != PlacementPool.BAND_5_9 && band >= pool.ceiling();
    }

    /**
     * Weight of a Writing task in the Writing band: Task 2 counts twice as much as Task 1, as in the IELTS test. A task
     * that is not marked {@code TASK_2} counts once.
     */
    public static double writingTaskWeight(Object task) {
        return "TASK_2".equals(task) ? 2.0 : 1.0;
    }

    /** Mean of the skill bands, rounded to the nearest half band (a tie rounds up). */
    public static double overallBand(Collection<Double> skillBands) {
        if (skillBands == null || skillBands.isEmpty()) {
            throw new IllegalArgumentException("Cần ít nhất một điểm band kỹ năng để tính điểm tổng.");
        }
        return roundToHalf(skillBands.stream().mapToDouble(Double::doubleValue).average().orElseThrow());
    }

    /** Nearest half band; a tie rounds up. */
    private static double roundToHalf(double band) {
        return Math.floor(band * 2 + 0.5) / 2;
    }
}
