package com.forgetops.counsel;

import com.forgetops.counsel.CounselModel.CopyGroup;
import com.forgetops.counsel.CounselModel.GroupDecision;
import com.forgetops.counsel.CounselModel.LegalHold;
import com.forgetops.counsel.CounselModel.Policy;
import com.forgetops.counsel.CounselModel.RequestKind;
import com.forgetops.testsupport.Fakes;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import static com.forgetops.counsel.CounselModel.Decision.ERASE;
import static com.forgetops.counsel.CounselModel.Decision.HOLD;
import static com.forgetops.counsel.CounselModel.Decision.KEEP;
import static com.forgetops.counsel.CounselModel.Decision.RETAIN;
import static com.forgetops.counsel.CounselModel.RequestKind.ERASE_ALL;
import static com.forgetops.counsel.CounselModel.RequestKind.WITHDRAW_PURPOSES;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Day 10: the policy file and the engine that applies it. No LLM anywhere in here. */
class PolicyTest {

    private static final Policy POLICY = Fakes.policy();
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 23);
    private static final Instant DEC_2026 = at(2026, 12, 23);

    @Test
    void theRealPolicyFileLoadsAndRecordsItsOwnFingerprint() {
        assertThat(POLICY.version()).isEqualTo("2026-12-26.1");
        assertThat(POLICY.rules()).extracting(CounselModel.Rule::id)
                .containsExactly("TAX-INVOICES", "MARKETING-OBJECTION", "AI-TRAINING-CONSENT", "ERASE-ON-REQUEST");
        assertThat(POLICY.sha256()).hasSize(64);
        assertThat(PolicyLoader.parse(minimal("billing", "ERASE")).sha256())
                .isNotEqualTo(PolicyLoader.parse(minimal("billing", "ERASE") + "\n# a comment").sha256());
    }

    @Test
    void aBrokenPolicyStopsTheAppInsteadOfErasingTheWrongThing() {
        assertThatThrownBy(() -> PolicyLoader.parse(minimal("billing", "SHRED")))
                .hasMessageContaining("unknown decision");
        assertThatThrownBy(() -> PolicyLoader.parse(minimal("billing", "RETAIN")))
                .hasMessageContaining("RETAIN needs retain.months");
        assertThatThrownBy(() -> PolicyLoader.parse(minimal("billing", "HOLD")))
                .hasMessageContaining("HOLD comes from legal holds");
        assertThatThrownBy(() -> PolicyLoader.parse(minimal("loyalty", "ERASE")))
                .hasMessageContaining("does not declare");
        assertThatThrownBy(() -> PolicyLoader.parse(minimal("billing", "ERASE") + """
                  - id: R1
                    purpose: billing
                    decide: ERASE
                    basis: twice
                """)).hasMessageContaining("Two rules are called R1");
        assertThatThrownBy(() -> PolicyLoader.parse("""
                version: "x"
                purposes: {billing: Invoices}
                rules:
                  - id: R1
                    purpose: billing
                    requests: [FORGET_ME_MAYBE]
                    decide: ERASE
                    basis: b
                """)).hasMessageContaining("unknown request kind");
        assertThatThrownBy(() -> PolicyLoader.parse("- just a list")).hasMessageContaining("YAML map");
        // The bug this guards against: YAML 1.1 turns the bare key "on" into the boolean true, so
        // "on: [ERASE_ALL]" would be dropped and the rule would apply to EVERY kind of request.
        assertThatThrownBy(() -> PolicyLoader.parse("""
                version: "x"
                purposes: {billing: Invoices}
                rules:
                  - id: R1
                    purpose: billing
                    on: [ERASE_ALL]
                    decide: ERASE
                    basis: b
                """)).hasMessageContaining("unknown key 'true'");
    }

    @Test
    void invoicesAreKeptUntil72MonthsAfterTheAnnualReturnIsDue() {
        // Dec 2026 falls in FY 2026-27; its annual return is due 31 Dec 2027; plus 72 months.
        assertThat(until(at(2026, 12, 23))).isEqualTo(LocalDate.of(2033, 12, 31));
        assertThat(until(at(2027, 3, 31))).isEqualTo(LocalDate.of(2033, 12, 31));   // still FY 2026-27
        assertThat(until(at(2027, 4, 1))).isEqualTo(LocalDate.of(2034, 12, 31));    // FY 2027-28 starts
        // 31 March, 23:00 in India is 17:30 UTC: the legal date is the Indian one.
        assertThat(until(Instant.parse("2027-03-31T17:30:00Z"))).isEqualTo(LocalDate.of(2033, 12, 31));
        assertThat(until(Instant.parse("2027-03-31T18:31:00Z"))).isEqualTo(LocalDate.of(2034, 12, 31));
    }

    @Test
    void forgetMeErasesEverythingExceptWhatTaxLawRequires() {
        GroupDecision chat = decide(ERASE_ALL, List.of(), "chat.transcripts", "support", List.of());
        GroupDecision invoices = decide(ERASE_ALL, List.of(), "billing.invoices", "billing", List.of());
        GroupDecision offers = decide(ERASE_ALL, List.of(), "marketing.audience", "marketing", List.of());

        assertThat(chat.decision()).isEqualTo(ERASE);
        assertThat(chat.ruleId()).isEqualTo("ERASE-ON-REQUEST");
        assertThat(invoices.decision()).isEqualTo(RETAIN);
        assertThat(invoices.retainUntil()).isEqualTo("2033-12-31");
        assertThat(invoices.basis()).contains("CGST Act 2017 s.36");
        assertThat(offers.decision()).isEqualTo(ERASE);
        assertThat(offers.ruleId()).isEqualTo("MARKETING-OBJECTION");
    }

    @Test
    void stoppingMarketingTouchesNothingElse() {
        List<String> withdrawn = List.of("marketing");
        assertThat(decide(WITHDRAW_PURPOSES, withdrawn, "marketing.audience", "marketing", List.of()).decision())
                .isEqualTo(ERASE);
        GroupDecision chat = decide(WITHDRAW_PURPOSES, withdrawn, "chat.transcripts", "support", List.of());
        assertThat(chat.decision()).isEqualTo(KEEP);
        assertThat(chat.ruleId()).isEqualTo("NOT-WITHDRAWN");
        // Even withdrawing "billing" can't remove invoices early: the law, not her consent, keeps them.
        assertThat(decide(WITHDRAW_PURPOSES, List.of("billing"), "billing.invoices", "billing", List.of()).decision())
                .isEqualTo(RETAIN);
        // A withdrawn purpose no rule mentions is simply erased.
        GroupDecision delivery = decide(WITHDRAW_PURPOSES, List.of("delivery"), "postgres.personal_record", "delivery", List.of());
        assertThat(delivery.decision()).isEqualTo(ERASE);
        assertThat(delivery.ruleId()).isEqualTo("DEFAULT-ERASE");
    }

    @Test
    void aLegalHoldBeatsEveryRuleAndSaysWhatHappensWhenReleased() {
        UUID priya = UUID.randomUUID();
        LegalHold onChat = hold(priya, List.of("chat.transcripts"), null);
        LegalHold everything = hold(priya, List.of(), null);
        LegalHold released = hold(priya, List.of("chat.transcripts"), Instant.now());

        GroupDecision chat = decide(ERASE_ALL, List.of(), "chat.transcripts", "support", List.of(onChat));
        assertThat(chat.decision()).isEqualTo(HOLD);
        assertThat(chat.holdCase()).isEqualTo("CC-2026-118");
        assertThat(chat.whenReleased()).isEqualTo(ERASE);
        assertThat(chat.outcome()).isEqualTo(ERASE);
        assertThat(decide(ERASE_ALL, List.of(), "agent.memory", "support", List.of(onChat)).decision()).isEqualTo(ERASE);

        GroupDecision invoices = decide(ERASE_ALL, List.of(), "billing.invoices", "billing", List.of(everything));
        assertThat(invoices.decision()).isEqualTo(HOLD);
        assertThat(invoices.whenReleased()).isEqualTo(RETAIN);
        assertThat(invoices.retainUntil()).isEqualTo("2033-12-31");

        assertThat(decide(ERASE_ALL, List.of(), "chat.transcripts", "support", List.of(released)).decision())
                .isEqualTo(ERASE);
    }

    @Test
    void whenTheRetentionPeriodEndsTheSameRuleNowSaysErase() {
        CopyGroup invoices = new CopyGroup("billing.invoices", "billing", 2, DEC_2026);
        assertThat(PolicyEngine.decide(POLICY, ERASE_ALL, List.of(), invoices, List.of(), LocalDate.of(2033, 12, 31))
                .decision()).isEqualTo(RETAIN);                     // the last day it must be kept
        GroupDecision after = PolicyEngine.decide(POLICY, ERASE_ALL, List.of(), invoices, List.of(), LocalDate.of(2034, 1, 1));
        assertThat(after.decision()).isEqualTo(ERASE);
        assertThat(after.ruleId()).isEqualTo("TAX-INVOICES");
        assertThat(after.basis()).contains("ended on 2033-12-31");
        assertThat(PolicyEngine.endOf(LocalDate.of(2033, 12, 31))).isEqualTo(Instant.parse("2033-12-31T18:30:00Z"));
    }

    // ---------------------------------------------------------------- helpers

    private static GroupDecision decide(RequestKind kind, List<String> withdrawn, String store, String purpose,
                                        List<LegalHold> holds) {
        return PolicyEngine.decide(POLICY, kind, withdrawn, new CopyGroup(store, purpose, 3, DEC_2026), holds, TODAY);
    }

    private static LocalDate until(Instant copy) {
        return PolicyEngine.retainUntil(new CopyGroup("billing.invoices", "billing", 1, copy), 72,
                CounselModel.RetentionClock.INDIAN_FY_ANNUAL_RETURN);
    }

    private static Instant at(int y, int m, int d) {
        return LocalDate.of(y, m, d).atStartOfDay(ZoneId.of("Asia/Kolkata")).plusHours(12).toInstant();
    }

    private static LegalHold hold(UUID subject, List<String> stores, Instant releasedAt) {
        return new LegalHold(UUID.randomUUID(), subject, stores, "CC-2026-118", "Consumer complaint about a refund",
                "legal-asha", Instant.now(), releasedAt == null ? null : "legal-asha", releasedAt);
    }

    private static String minimal(String purpose, String decide) {
        return """
                version: "t"
                purposes:
                  billing: Invoices
                rules:
                  - id: R1
                    purpose: %s
                    decide: %s
                    basis: test
                """.formatted(purpose, decide);
    }

}
