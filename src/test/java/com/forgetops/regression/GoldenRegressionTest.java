package com.forgetops.regression;

import com.forgetops.regression.GoldenAnswerer.GoldenAnswer;
import com.forgetops.regression.GoldenModel.Comparison;
import com.forgetops.regression.GoldenModel.GoldenQuestion;
import com.forgetops.regression.GoldenModel.Result;
import com.forgetops.regression.GoldenModel.Run;
import com.forgetops.regression.GoldenModel.RunRequest;
import com.forgetops.regression.GoldenModel.Stored;
import com.forgetops.regression.GoldenModel.Verdict;
import com.forgetops.testsupport.Fakes.FakeGoldenRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Every verdict the golden check can give, with a scripted assistant. */
class GoldenRegressionTest {

    private static final GoldenQuestion RAHUL_ORDER =
            new GoldenQuestion("rahul-order", "cust-rahul", "What is the order number?", List.of("4521"));

    private final Map<String, List<String>> evidence = new HashMap<>();
    private final Map<String, String> answers = new HashMap<>();
    private boolean flaky;
    private int noisyCalls;
    private int calls;
    private FakeGoldenRepository repository;
    private GoldenRegression regression;

    @BeforeEach
    void setUp() {
        evidence.put("cust-rahul", List.of("customer said: my refund for order 4521, my friend Priya Sharma"));
        answers.put("cust-rahul", "Rahul's order number is 4521.");
        GoldenAnswerer answerer = (customerRef, question) -> {
            calls++;
            String answer = answers.get(customerRef) + (flaky ? " (" + calls + ")" : "");
            if (noisyCalls > 0) {
                noisyCalls--;
                answer = answer.replace("number is", "number's");            // one word, as a cache hiccup might
            }
            return new GoldenAnswer(answer, evidence.get(customerRef));
        };
        repository = new FakeGoldenRepository();
        regression = new GoldenRegression(answerer, repository);
    }

    @Test
    void theBaselineAsksEveryQuestionTwiceAndStoresOnlyHashes() {
        Run before = regression.run("s", new RunRequest("before", null, List.of(RAHUL_ORDER)));

        assertThat(calls).isEqualTo(2);
        assertThat(before.passed()).isTrue();
        Result r = before.results().getFirst();
        assertThat(r.repeatable()).isTrue();
        assertThat(r.answer()).isEqualTo("Rahul's order number is 4521.");     // shown to the operator...
        Stored stored = repository.find("s", "before").get("rahul-order");
        assertThat(stored.answerSha256()).hasSize(64).doesNotContain("4521"); // ...but only its hash is kept
    }

    @Test
    void untouchedEvidenceAndTheSameAnswerIsUnchanged() {
        regression.run("s", new RunRequest("before", null, List.of(RAHUL_ORDER)));

        Comparison c = after().comparisons().getFirst();

        assertThat(c.verdict()).isEqualTo(Verdict.UNCHANGED);
        assertThat(c.evidenceChanged()).isFalse();
    }

    @Test
    void editedEvidenceThatKeepsEveryFactPasses() {
        regression.run("s", new RunRequest("before", null, List.of(RAHUL_ORDER)));
        evidence.put("cust-rahul", List.of("customer said: my refund for order 4521, my friend [forgotten]"));

        Run after = after();

        assertThat(after.comparisons().getFirst().verdict()).isEqualTo(Verdict.EDITED_FACTS_KEPT);
        assertThat(after.passed()).isTrue();
    }

    @Test
    void aFactThatDisappearedIsCollateralDamage() {
        regression.run("s", new RunRequest("before", null, List.of(RAHUL_ORDER)));
        evidence.put("cust-rahul", List.of("customer said: my refund, my friend [forgotten]"));
        answers.put("cust-rahul", "Not in the notes.");

        Run after = after();

        assertThat(after.comparisons().getFirst().verdict()).isEqualTo(Verdict.FACTS_MISSING);
        assertThat(after.comparisons().getFirst().missing()).containsExactly("4521");
        assertThat(after.passed()).isFalse();
    }

    @Test
    void sameEvidenceButADifferentAnswerFromARepeatableModelFails() {
        regression.run("s", new RunRequest("before", null, List.of(RAHUL_ORDER)));
        answers.put("cust-rahul", "The order is 4521, refund pending.");

        Run after = after();

        assertThat(after.comparisons().getFirst().verdict()).isEqualTo(Verdict.CHANGED);
        assertThat(after.comparisons().getFirst().extraAsks()).isEqualTo(2);    // it never came back
        assertThat(after.passed()).isFalse();
    }

    @Test
    void aOneOffWordChangeFromTheSameEvidenceIsAskedAgainAndTheBaselineAnswerComesBack() {
        regression.run("s", new RunRequest("before", null, List.of(RAHUL_ORDER)));
        noisyCalls = 1;

        Comparison c = after().comparisons().getFirst();

        assertThat(c.verdict()).isEqualTo(Verdict.UNCHANGED);
        assertThat(c.extraAsks()).isEqualTo(1);
    }

    @Test
    void aModelThatWasNotRepeatableInTheBaselineCannotBeComparedByteForByte() {
        flaky = true;
        Run before = regression.run("s", new RunRequest("before", null, List.of(RAHUL_ORDER)));
        assertThat(before.results().getFirst().repeatable()).isFalse();

        Run after = after();

        assertThat(after.comparisons().getFirst().verdict()).isEqualTo(Verdict.NOT_REPEATABLE);
        assertThat(after.passed()).isTrue();                                   // the facts are still there
    }

    @Test
    void comparingWithARunThatNeverHappenedFails() {
        Run after = after();

        assertThat(after.comparisons().getFirst().verdict()).isEqualTo(Verdict.NO_BASELINE);
        assertThat(after.passed()).isFalse();
    }

    private Run after() {
        return regression.run("s", new RunRequest("after", "before", List.of(RAHUL_ORDER)));
    }
}
