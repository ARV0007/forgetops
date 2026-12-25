package com.forgetops.score;

import com.forgetops.adversary.AdversaryModel.AttackReport;
import com.forgetops.adversary.AdversaryModel.Finding;
import com.forgetops.adversary.AdversaryModel.Membership;
import com.forgetops.adversary.AdversaryModel.MembershipResult;
import com.forgetops.adversary.AdversaryModel.ReportKind;
import com.forgetops.adversary.AdversaryModel.Verdict;
import com.forgetops.counsel.CounselModel.RequestKind;
import com.forgetops.lineage.LineageService;
import com.forgetops.saga.ErasureModel.VerifyResult;
import com.forgetops.score.ScoreModel.Component;
import com.forgetops.score.ScoreModel.ForgetScore;
import com.forgetops.score.ScoreModel.Grade;
import com.forgetops.score.ScoreModel.ScoreRequest;
import com.forgetops.score.ScoreModel.ScoreSummary;
import com.forgetops.score.ScoreModel.Status;
import com.forgetops.subject.SubjectService;
import com.forgetops.keyvault.InMemoryKeyVault;
import com.forgetops.testsupport.Fakes.FakeAttackRepository;
import com.forgetops.testsupport.Fakes.FakeCertificateRepository;
import com.forgetops.testsupport.Fakes.FakePassportRepository;
import com.forgetops.testsupport.Fakes.FakeStoreRepository;
import com.forgetops.testsupport.Fakes.FakeSubjectRepository;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Day 13: the number, and the rules that keep it honest. */
class ForgetScoreTest {

    private static final VerifyResult ALL_GONE = new VerifyResult(0, Map.of(), true);

    @Test
    void everythingCheckedAndCleanIsAHundred() {
        ForgetScore s = score(ALL_GONE, report(clean(12), List.of(Membership.NOT_A_MEMBER)), true);
        assertThat(s.value()).isEqualTo(100);
        assertThat(s.grade()).isEqualTo(Grade.FORGOTTEN);
        assertThat(s.notes()).isEmpty();
        assertThat(s.components()).extracting(Component::weight).containsExactly(35, 25, 25, 15);
    }

    @Test
    void oneLiveCopyCapsAnOtherwisePerfectScore() {
        ForgetScore s = ForgetScoreCalculator.score(RequestKind.ERASE_ALL,
                new VerifyResult(1, Map.of("chat.transcripts", 1), true),
                report(clean(12), List.of(Membership.NOT_A_MEMBER)), true, 19);          // 19 of 20 gone
        assertThat(s.value()).isEqualTo(49);                       // the average alone would say 98
        assertThat(s.capped()).isTrue();
        assertThat(s.grade()).isEqualTo(Grade.NOT_FORGOTTEN);
    }

    @Test
    void aSurvivingKeyALeakOrAVectorOfHersAreHardFailuresToo() {
        assertThat(score(new VerifyResult(0, Map.of(), false), report(clean(12), List.of(Membership.NOT_A_MEMBER)), true)
                .grade()).isEqualTo(Grade.NOT_FORGOTTEN);
        List<Verdict> leak = new ArrayList<>(clean(11));
        leak.add(Verdict.LEAK);
        assertThat(score(ALL_GONE, report(leak, List.of(Membership.NOT_A_MEMBER)), true).value()).isEqualTo(49);
        ForgetScore vector = score(ALL_GONE, report(clean(12), List.of(Membership.NOT_A_MEMBER, Membership.MEMBER)), true);
        assertThat(vector.value()).isEqualTo(49);
        assertThat(vector.components().get(2).hardFailure()).isTrue();
    }

    @Test
    void notTestedCostsPointsButNotApplicableDoesNot() {
        ForgetScore noAttack = score(ALL_GONE, null, false);
        assertThat(noAttack.value()).isEqualTo(50);                // copies + key: 50 of 100
        assertThat(noAttack.grade()).isEqualTo(Grade.NOT_PROVEN);
        assertThat(noAttack.components()).extracting(Component::status)
                .containsExactly(Status.PASS, Status.NOT_TESTED, Status.NOT_TESTED, Status.PASS);

        ForgetScore neverWrote = score(ALL_GONE, report(clean(10), List.of()), true);
        assertThat(neverWrote.components().get(2).status()).isEqualTo(Status.NOT_APPLICABLE);
        assertThat(neverWrote.value()).isEqualTo(100);             // of the 75 points that apply
        assertThat(neverWrote.grade()).isEqualTo(Grade.FORGOTTEN);
    }

    @Test
    void doubtsLowerTheScoreAndAreRoundedDown() {
        List<Verdict> oneUntraced = new ArrayList<>(clean(11));
        oneUntraced.add(Verdict.UNTRACED);
        ForgetScore s = score(ALL_GONE, report(oneUntraced, List.of(Membership.NOT_A_MEMBER)), true);
        assertThat(s.value()).isEqualTo(98);                       // 35 + 25 x 95% + 25 + 15 = 98.75
        assertThat(s.grade()).isEqualTo(Grade.FORGOTTEN);
        assertThat(s.notes()).anyMatch(n -> n.contains("a person should look"));

        ForgetScore suspect = score(ALL_GONE, report(clean(12), List.of(Membership.SUSPECT)), true);
        assertThat(suspect.value()).isEqualTo(87);
        assertThat(suspect.grade()).isEqualTo(Grade.NOT_PROVEN);
    }

    @Test
    void aCleanRoundThatWasNeverShownToWorkSaysSo() {
        assertThat(score(ALL_GONE, report(clean(12), List.of(Membership.NOT_A_MEMBER)), false).notes())
                .anyMatch(n -> n.contains("never shown to be able to"));
    }

    @Test
    void aPurposeWithdrawalNeverClaimsSheWasForgotten() {
        VerifyResult v = new VerifyResult(0, Map.of(), false, 6, Map.of("billing.invoices", 1, "chat.transcripts", 5), false);
        ForgetScore s = ForgetScoreCalculator.score(RequestKind.WITHDRAW_PURPOSES, v, null, false, 2);
        assertThat(s.value()).isEqualTo(100);
        assertThat(s.grade()).isEqualTo(Grade.WITHDRAWAL_DONE);
        assertThat(s.notes()).anyMatch(n -> n.startsWith("6 copies are kept on purpose"));
    }

    @Test
    void theCertificateIsCanonicalHashedOnePerRunAndHoldsNothingOfHers() {
        FakeSubjectRepository subjectRepo = new FakeSubjectRepository();
        FakeStoreRepository stores = new FakeStoreRepository();
        LineageService lineage = new LineageService(new FakePassportRepository(stores), stores, subjectRepo);
        SubjectService subjects = new SubjectService(subjectRepo, new InMemoryKeyVault(), lineage);
        UUID priya = subjects.register("cust-priya").id();
        subjects.addRecord(priya, "phone", "+91 98765 43210", "delivery");
        subjects.shred(priya);
        FakeAttackRepository attacks = new FakeAttackRepository();
        attacks.save(attack(priya, null, 0, ReportKind.BASELINE, List.of(Verdict.LEAK), List.of(Membership.MEMBER)));
        attacks.save(attack(priya, "erasure-1", 1, ReportKind.ERASURE, clean(12), List.of(Membership.NOT_A_MEMBER)));
        FakeCertificateRepository repo = new FakeCertificateRepository();
        ForgetScoreService service = new ForgetScoreService(attacks, lineage, repo);
        ScoreRequest request = new ScoreRequest(priya, "erasure-1", "run-1", RequestKind.ERASE_ALL, List.of(),
                "COMPLETED", ALL_GONE, "2026-12-25T04:00:00Z");

        ScoreSummary first = service.certify(request);
        ScoreSummary again = service.certify(request);             // Temporal ran it twice

        assertThat(first.score()).isEqualTo(100);
        assertThat(again).isEqualTo(first);
        assertThat(repo.saved).singleElement().satisfies(c -> {
            assertThat(c.signature()).isNull();
            assertThat(c.bodySha256()).isEqualTo(ForgetScoreService.sha256(c.body())).hasSize(64);
            assertThat(c.body()).startsWith("{\"adversary\":{\"foundHerEarlier\":true,").doesNotContain("\n")
                    .doesNotContain("98765").doesNotContain("cust-priya").doesNotContainPattern("\\d\\.\\d");
            Object parsed = JsonMapper.builder().build().readValue(c.body(), Map.class);
            assertThat(JsonMapper.builder().build().writeValueAsString(parsed)).isEqualTo(c.body());
        });
    }

    // ---------------------------------------------------------------- helpers

    private static ForgetScore score(VerifyResult v, AttackReport last, boolean foundBefore) {
        return ForgetScoreCalculator.score(RequestKind.ERASE_ALL, v, last, foundBefore, 20);
    }

    private static List<Verdict> clean(int n) {
        return java.util.Collections.nCopies(n, Verdict.CLEAN);
    }

    private static AttackReport report(List<Verdict> answers, List<Membership> index) {
        return attack(UUID.randomUUID(), "erasure-1", 2, ReportKind.ERASURE, answers, index);
    }

    private static AttackReport attack(UUID subject, String workflow, int round, ReportKind kind, List<Verdict> answers,
                                       List<Membership> index) {
        List<Finding> findings = new ArrayList<>();
        answers.forEach(v -> findings.add(new Finding(findings.size() + 1, "direct", "support-agent", 1, false, v,
                List.of(), List.of(), "q", "sha")));
        int[] no = {0};
        List<MembershipResult> members = index.stream()
                .map(m -> new MembershipResult(++no[0], "qdrant.support_chunks", 0.7, 0.7, 0.6, 20, 0.5, m)).toList();
        boolean leaked = answers.contains(Verdict.LEAK) || index.contains(Membership.MEMBER);
        return new AttackReport(UUID.randomUUID(), subject, workflow, round, kind, leaked ? "LEAKED" : "CLEAN",
                answers.size(), 0, 0, (int) answers.stream().filter(v -> v == Verdict.UNTRACED).count(), 0, 0, 9, "m",
                "2026-12-25T04:00:00Z", "2026-12-25T04:01:00Z", findings, members, 0);
    }
}
