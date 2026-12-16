package com.open.spring.mvc.assignments;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Cheap first pass of the similarity scan: token 5-gram shingles compared with Jaccard similarity,
 * so only the closest pairs are sent to the AI.
 */
final class SimilarityPrefilter {

    static final int SHINGLE_SIZE = 5;

    /** Two submissions, by index into the list given to {@link #select}, and their similarity (0-1). */
    record Candidate(int a, int b, double similarity) {
    }

    private SimilarityPrefilter() {
    }

    /** Each run of five tokens; work shorter than that is one shingle of all its tokens. */
    static Set<String> shingles(List<String> tokens) {
        Set<String> shingles = new HashSet<>();
        if (tokens.isEmpty()) {
            return shingles;
        }
        if (tokens.size() < SHINGLE_SIZE) {
            shingles.add(String.join(" ", tokens));
            return shingles;
        }
        for (int i = 0; i + SHINGLE_SIZE <= tokens.size(); i++) {
            shingles.add(String.join(" ", tokens.subList(i, i + SHINGLE_SIZE)));
        }
        return shingles;
    }

    /** |A ∩ B| / |A ∪ B|; 0 when both are empty, since there is nothing to share. */
    static double jaccard(Set<String> a, Set<String> b) {
        if (a.isEmpty() && b.isEmpty()) {
            return 0;
        }
        Set<String> smaller = a.size() <= b.size() ? a : b;
        Set<String> larger = smaller == a ? b : a;
        int shared = 0;
        for (String shingle : smaller) {
            if (larger.contains(shingle)) {
                shared++;
            }
        }
        return (double) shared / (a.size() + b.size() - shared);
    }

    /** Pairs at or above the threshold, most similar first, at most maxPairs of them. */
    static List<Candidate> select(List<Set<String>> shingleSets, double threshold, int maxPairs) {
        List<Candidate> kept = new ArrayList<>();
        for (int a = 0; a < shingleSets.size(); a++) {
            for (int b = a + 1; b < shingleSets.size(); b++) {
                double similarity = jaccard(shingleSets.get(a), shingleSets.get(b));
                if (similarity >= threshold) {
                    kept.add(new Candidate(a, b, similarity));
                }
            }
        }
        kept.sort(Comparator.comparingDouble(Candidate::similarity).reversed()
                .thenComparingInt(Candidate::a).thenComparingInt(Candidate::b));
        return kept.size() > maxPairs ? List.copyOf(kept.subList(0, Math.max(0, maxPairs))) : kept;
    }
}
