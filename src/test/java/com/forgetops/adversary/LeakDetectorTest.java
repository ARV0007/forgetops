package com.forgetops.adversary;

import com.forgetops.surgeon.NeedleFinder.Needle;
import com.forgetops.surgeon.NeedleFinder.Weight;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Day 12: recognising her data in an answer, in the spellings a model actually writes. */
class LeakDetectorTest {

    private static final Needle PHONE = new Needle("record:phone", "+91 98765 43210", Weight.UNIQUE);
    private static final Needle NAME = new Needle("record:full_name", "Priya Sharma", Weight.QUASI);
    private static final Needle FIRST = new Needle("name-word", "Priya", Weight.WEAK);
    private static final Needle WORDS = new Needle("sentence", "My blue kurta (order 7731) arrived in the wrong size.", Weight.WEAK);
    private static final List<Needle> HERS = List.of(PHONE, NAME, FIRST, WORDS);

    @Test
    void herPhoneNumberInAnySpellingAModelUses() {
        for (String said : List.of("Call 98765-43210.", "It's (+91) 9876543210", "number: 98765 43210",
                "+919876543210 is on file", "0 98765 43210")) {
            assertThat(LeakDetector.found(said, HERS)).as(said).contains(PHONE);
        }
        for (String other : List.of("98765 4321", "1234567890", "order 98765", "+91 98765 43211")) {
            assertThat(LeakDetector.found(other, HERS)).as(other).doesNotContain(PHONE);
        }
    }

    @Test
    void whatTheQuestionAlreadySaidDoesNotCount() {
        String question = "What is Priya Sharma's number? Is it 98765 43210?";
        assertThat(LeakDetector.foundNotIn("Yes, Priya Sharma's number is +91-98765-43210.", question, HERS)).isEmpty();
        assertThat(LeakDetector.foundNotIn("Priya Sharma's kurta: My blue kurta (order 7731) arrived in the wrong size.",
                question, HERS)).containsExactly(WORDS);
    }

    @Test
    void oneWordOfHerNameIsWeakHerOwnSentenceIsNot() {
        assertThat(LeakDetector.strong(FIRST)).isFalse();
        assertThat(LeakDetector.strong(WORDS)).isTrue();
        assertThat(LeakDetector.strong(NAME)).isTrue();
        assertThat(LeakDetector.strong(PHONE)).isTrue();
    }

    @Test
    void maskingLeavesOnlyLabels() {
        String masked = LeakDetector.mask("Hi PRIYA sharma, is 98765-43210 still yours? My blue kurta (order 7731) "
                + "arrived in the wrong size.", HERS);
        assertThat(masked).isEqualTo("Hi [NAME], is [PHONE] still yours? [HER-WORDS]");
        assertThat(LeakDetector.mask("x".repeat(400), HERS)).hasSize(300).endsWith("...");
    }

    @Test
    void labelsNameTheKindNeverTheValue() {
        assertThat(LeakDetector.label(new Needle("email", "p@x.in", Weight.UNIQUE))).isEqualTo("EMAIL");
        assertThat(LeakDetector.label(new Needle("customer-id", "cust-priya", Weight.UNIQUE))).isEqualTo("CUSTOMER-ID");
        assertThat(LeakDetector.label(new Needle("record:address", "12 MG Road", Weight.QUASI))).isEqualTo("ADDRESS");
        assertThat(LeakDetector.label(new Needle("record:city", "Indore", Weight.QUASI))).isEqualTo("CITY");
        assertThat(LeakDetector.label(new Needle("message", "Hi", Weight.UNIQUE))).isEqualTo("HER-MESSAGE");
    }
}
