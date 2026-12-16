package com.open.spring.mvc.assignments;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;

/** What the scan compares: comments, headers and whitespace removed, lowercase. */
class SimilarityTextTest {

    @Test
    void removesCommentsHeadersAndWhitespaceAndLowercases() {
        String raw = """
                --- Main.java ---
                /* Starter
                   code */
                public   class Main {   // entry
                    String url = "https://example.com"; # not python
                }

                --- reflection.md ---
                # My Answer
                I Learned <!-- hidden --> Loops
                """;
        assertEquals("public class main {\nstring url = \"https://example.com\";\n}\ni learned loops",
                SimilarityText.normalize(raw));
    }

    @Test
    void keepsHashThatIsNotAComment() {
        assertEquals("#include <stdio.h>\ncolor: #fff;", SimilarityText.normalize("#include <stdio.h>\ncolor: #fff;"));
    }

    @Test
    void tokensAreWordsAndSingleSymbols() {
        assertEquals(List.of("x", "=", "1", ";"), SimilarityText.tokens("x=1;"));
        assertEquals(SimilarityText.tokens("x = 1 ;"), SimilarityText.tokens("x=1;"));
    }

    @Test
    void nothingToReadIsEmpty() {
        assertEquals("", SimilarityText.normalize(null));
        assertEquals("", SimilarityText.normalize("// only a comment\n   \n"));
    }
}
