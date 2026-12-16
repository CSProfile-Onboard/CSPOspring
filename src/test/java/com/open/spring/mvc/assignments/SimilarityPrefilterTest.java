package com.open.spring.mvc.assignments;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

/** The shingle and Jaccard math that decides which pairs reach the AI. */
class SimilarityPrefilterTest {

    private static Set<String> shinglesOf(String text) {
        return SimilarityPrefilter.shingles(SimilarityText.tokens(SimilarityText.normalize(text)));
    }

    private static Set<String> numbered(int from, int to) {
        return IntStream.range(from, to).mapToObj(i -> "s" + i).collect(Collectors.toCollection(HashSet::new));
    }

    @Test
    void identicalWorkIsOne() {
        Set<String> a = shinglesOf("int total = 0; for (int i = 0; i < n; i++) { total += i; }");
        Set<String> b = shinglesOf("int total=0;\n// sum\nfor (int i=0;i<n;i++){ total+=i; }");
        assertEquals(1.0, SimilarityPrefilter.jaccard(a, b));
    }

    @Test
    void disjointWorkIsZero() {
        assertEquals(0.0, SimilarityPrefilter.jaccard(shinglesOf("alpha beta gamma delta epsilon zeta"),
                shinglesOf("one two three four five six")));
        assertEquals(0.0, SimilarityPrefilter.jaccard(Set.of(), Set.of()));
    }

    @Test
    void shinglesAreFiveTokenRunsAndShortWorkIsOneShingle() {
        assertEquals(Set.of("a b c d e", "b c d e f"), SimilarityPrefilter.shingles(List.of("a", "b", "c", "d", "e", "f")));
        assertEquals(Set.of("x = 1"), SimilarityPrefilter.shingles(List.of("x", "=", "1")));
        assertTrue(SimilarityPrefilter.shingles(List.of()).isEmpty());
    }

    @Test
    void thresholdIsInclusive() {
        // 3 shared of 10 in all: exactly 0.3.
        Set<String> a = numbered(0, 6);
        Set<String> b = numbered(3, 7);
        b.addAll(numbered(100, 103)); // shared s3-s5; union 6 + 7 - 3 = 10
        assertEquals(0.3, SimilarityPrefilter.jaccard(a, b));
        assertEquals(1, SimilarityPrefilter.select(List.of(a, b), 0.3, 40).size());

        // 3 shared of 11: just under.
        Set<String> c = new HashSet<>(b);
        c.add("extra");
        assertTrue(SimilarityPrefilter.jaccard(a, c) < 0.3);
        assertTrue(SimilarityPrefilter.select(List.of(a, c), 0.3, 40).isEmpty());
    }

    @Test
    void keepsTheMostSimilarPairsFirstUpToTheLimit() {
        Set<String> base = numbered(0, 10);
        Set<String> nine = numbered(0, 9);   // 0.9 with base
        Set<String> five = numbered(0, 5);   // 0.5 with base
        Set<String> other = numbered(50, 60);
        List<SimilarityPrefilter.Candidate> kept =
                SimilarityPrefilter.select(List.of(base, nine, five, other), 0.3, 2);
        assertEquals(2, kept.size());
        assertEquals(new SimilarityPrefilter.Candidate(0, 1, 0.9), kept.get(0));
        assertEquals(0.5555555555555556, kept.get(1).similarity()); // nine and five: 5 of 9
        assertTrue(SimilarityPrefilter.select(List.of(base, nine), 0.3, 0).isEmpty());
    }
}
