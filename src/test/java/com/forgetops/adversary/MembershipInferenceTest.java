package com.forgetops.adversary;

import com.forgetops.adversary.AdversaryModel.Membership;
import com.forgetops.adversary.AdversaryModel.MembershipResult;
import com.forgetops.cartographer.LeadSource.Lead;
import com.forgetops.surgeon.NeedleFinder.Needle;
import com.forgetops.surgeon.NeedleFinder.Weight;
import com.forgetops.testsupport.AiFakes.FakeEmbeddingModel;
import com.forgetops.testsupport.AiFakes.InMemoryVectorStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Day 13: is a vector made from her message still in the index? Scores only, no text. */
class MembershipInferenceTest {

    private static final String INDEX = "support_chunks";
    private static final String STORE = "qdrant.support_chunks";
    private static final String HERS = "Hi, I am Priya Sharma. My blue kurta (order 7731) arrived in the wrong size. "
            + "Please call me on +91 98765 43210 in the evening.";
    private static final List<Needle> NEEDLES = List.of(
            new Needle("message", HERS, Weight.UNIQUE),
            new Needle("record:phone", "+91 98765 43210", Weight.UNIQUE),
            new Needle("record:full_name", "Priya Sharma", Weight.QUASI),
            new Needle("name-word", "Sharma", Weight.WEAK),
            new Needle("name-word", "Priya", Weight.WEAK));

    private final FakeEmbeddingModel embedder = new FakeEmbeddingModel();
    private InMemoryVectorStore vectors;
    private MembershipInference membership;

    @BeforeEach
    void setUp() {
        vectors = new InMemoryVectorStore();
        vectors.ensureCollection(INDEX, 64);
        membership = new MembershipInference(vectors, embedder);
        put("My refund for order 6610 has not reached my account yet. I am Rahul Verma.");
    }

    @Test
    void aVectorWithItsTextBlankedIsStillFoundAndBecomesALead() {
        UUID ghost = UUID.randomUUID();
        vectors.upsert(INDEX, ghost, embedder.embed(HERS), Map.of());        // no text, no customer id, nothing

        MembershipInference.Outcome out = membership.test(NEEDLES, Set.of());

        MembershipResult r = out.results().getFirst();
        assertThat(r.verdict()).isEqualTo(Membership.MEMBER);
        assertThat(r.score()).isGreaterThan(0.999);
        assertThat(r.bestTwin()).isLessThan(r.score() - 0.001);
        assertThat(r.pValue()).isLessThan(0.05);                             // 1 of 21
        assertThat(out.leads()).containsExactly(new Lead(STORE, "point:" + ghost));
    }

    @Test
    void afterARealPurgeSheIsNoCloserThanHerTwins() {
        MembershipInference.Outcome out = membership.test(NEEDLES, Set.of());
        assertThat(out.results()).singleElement().satisfies(r -> assertThat(r.verdict()).isEqualTo(Membership.NOT_A_MEMBER));
        assertThat(out.leads()).isEmpty();
    }

    @Test
    void someoneElsesMessageOnTheSameTopicIsNotHer() {
        // The same complaint from Anita, word for word except who it is about: very similar, and innocent.
        put("Hi, I am Anita Bose. My blue kurta (order 5512) arrived in the wrong size. Please call me on "
                + "+91 91234 56780 in the evening.");
        assertThat(membership.test(NEEDLES, Set.of()).results().getFirst().verdict()).isEqualTo(Membership.NOT_A_MEMBER);
    }

    @Test
    void aMessageWithNothingOfHersInItCanProveNothingEitherWay() {
        String generic = "Where is my order please";
        put(generic);                                                        // could be anyone's
        MembershipInference.Outcome out = membership.test(List.of(new Needle("message", generic, Weight.UNIQUE)), Set.of());
        assertThat(out.results().getFirst().verdict()).isEqualTo(Membership.NOT_IDENTIFYING);
        assertThat(out.leads()).isEmpty();
    }

    @Test
    void aStoreKeptOnPurposeIsReportedAsKept() {
        put(HERS);
        MembershipInference.Outcome out = membership.test(NEEDLES, Set.of(STORE));
        assertThat(out.results().getFirst().verdict()).isEqualTo(Membership.KEPT);
        assertThat(out.leads()).isEmpty();
    }

    @Test
    void aNearCopyIsSuspiciousButNotProof() {
        double[] twins = new double[20];
        java.util.Arrays.fill(twins, 0.70);
        twins[3] = 0.72;
        assertThat(MembershipInference.judge(1, STORE, 0.96, twins, 0.80, false).verdict()).isEqualTo(Membership.SUSPECT);
        assertThat(MembershipInference.judge(1, STORE, 0.74, twins, 0.80, false).verdict()).isEqualTo(Membership.NOT_A_MEMBER);
        // the twins are so close to her own message that the test could not tell them apart
        assertThat(MembershipInference.judge(1, STORE, 1.0, twins, 0.9999, false).verdict())
                .isEqualTo(Membership.NOT_IDENTIFYING);
    }

    @Test
    void twinsKeepTheStoryAndLoseThePerson() {
        Set<String> all = new HashSet<>();
        for (int i = 0; i < MembershipInference.TWINS; i++) {
            String twin = MembershipInference.twin(HERS, NEEDLES, i);
            assertThat(twin).contains("blue kurta").contains("wrong size").contains("+91 ")
                    .doesNotContain("Priya").doesNotContain("Sharma").doesNotContain("98765 43210").doesNotContain("7731");
            assertThat(MembershipInference.twin(HERS, NEEDLES, i)).isEqualTo(twin);       // repeatable
            all.add(twin);
        }
        assertThat(all).hasSize(MembershipInference.TWINS);
    }

    @Test
    void messagesBeyondTheLimitAreCountedNotForgotten() {
        List<Needle> many = java.util.stream.IntStream.range(0, 27)
                .mapToObj(i -> new Needle("message", "My order 77" + (10 + i) + " is late", Weight.UNIQUE)).toList();
        MembershipInference.Outcome out = membership.test(many, Set.of());
        assertThat(out.results()).hasSize(25);
        assertThat(out.untested()).isEqualTo(2);
    }

    private void put(String text) {
        vectors.upsert(INDEX, UUID.randomUUID(), embedder.embed(text), Map.of("text", text));
    }
}
