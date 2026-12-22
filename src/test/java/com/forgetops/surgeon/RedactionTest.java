package com.forgetops.surgeon;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RedactionTest {

    @Test
    void cutsEveryNeedleIgnoringCase() {
        String text = "Call PRIYA on +91 98765 43210 or visit 12 mg road, indore.";
        String cleaned = Redaction.redact(text, List.of("Priya", "+91 98765 43210", "12 MG Road, Indore"));

        assertThat(cleaned).isEqualTo("Call [forgotten] on [forgotten] or visit [forgotten].");
    }

    @Test
    void theLongestNeedleWins() {
        // If "Indore" were replaced first, the full address could never match any more.
        String cleaned = Redaction.redact("Lives at 12 MG Road, Indore", List.of("Indore", "12 MG Road, Indore"));

        assertThat(cleaned).isEqualTo("Lives at [forgotten]");
    }

    @Test
    void runningItTwiceChangesNothing() {
        List<String> needles = List.of("Priya", "98765 43210");
        String once = Redaction.redact("Priya: 98765 43210", needles);

        assertThat(Redaction.redact(once, needles)).isEqualTo(once);
        assertThat(Redaction.containsAny(once, needles)).isFalse();
    }

    @Test
    void noNeedlesMeansNoChange() {
        // An empty pattern would match between every character; that must never happen.
        assertThat(Redaction.redact("Rahul from Pune", List.of())).isEqualTo("Rahul from Pune");
        assertThat(Redaction.redact("Rahul from Pune", List.of(" ", ""))).isEqualTo("Rahul from Pune");
        assertThat(Redaction.containsAny("Rahul from Pune", List.of())).isFalse();
    }
}
