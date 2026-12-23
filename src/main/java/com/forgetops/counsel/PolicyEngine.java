package com.forgetops.counsel;

import com.forgetops.counsel.CounselModel.CopyGroup;
import com.forgetops.counsel.CounselModel.Decision;
import com.forgetops.counsel.CounselModel.GroupDecision;
import com.forgetops.counsel.CounselModel.LegalHold;
import com.forgetops.counsel.CounselModel.Policy;
import com.forgetops.counsel.CounselModel.RequestKind;
import com.forgetops.counsel.CounselModel.RetentionClock;
import com.forgetops.counsel.CounselModel.Rule;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Collection;
import java.util.List;

/**
 * The part of Counsel that DECIDES. Pure code, no LLM: the same policy, request, copies and holds
 * always give the same decisions, which is what an auditor (or a court) needs to see.
 *
 *   1. an active legal hold on the store         -> HOLD   (beats everything, even a deletion rule)
 *   2. a purpose she did not withdraw             -> KEEP   (only for WITHDRAW_PURPOSES)
 *   3. the first rule matching purpose/store/kind -> its decision (RETAIN gets an end date)
 *   4. nothing matched                            -> ERASE
 */
public final class PolicyEngine {

    /** Retention dates are legal dates in India: count them in Indian time. */
    static final ZoneId LEGAL_ZONE = ZoneId.of("Asia/Kolkata");

    private PolicyEngine() {
    }

    /** today: the legal date now (in India). A retention period that has ended no longer keeps anything. */
    public static GroupDecision decide(Policy policy, RequestKind kind, Collection<String> withdrawn,
                                       CopyGroup group, List<LegalHold> holds, LocalDate today) {
        GroupDecision underPolicy = policyDecision(policy, kind, withdrawn, group, today);
        for (LegalHold hold : holds) {
            if (hold.covers(group.store())) {
                return new GroupDecision(group.store(), group.purpose(), group.copies(), Decision.HOLD, "LEGAL-HOLD",
                        "Legal hold " + hold.caseRef() + ": " + hold.reason(), underPolicy.retainUntil(),
                        hold.caseRef(), underPolicy.decision());
            }
        }
        return underPolicy;
    }

    private static GroupDecision policyDecision(Policy policy, RequestKind kind, Collection<String> withdrawn,
                                                CopyGroup group, LocalDate today) {
        if (kind == RequestKind.WITHDRAW_PURPOSES && !withdrawn.contains(group.purpose())) {
            return new GroupDecision(group.store(), group.purpose(), group.copies(), Decision.KEEP, "NOT-WITHDRAWN",
                    "She did not withdraw '" + group.purpose() + "'; it continues on its own basis.", null, null, null);
        }
        for (Rule rule : policy.rules()) {
            if (matches(rule.purpose(), group.purpose()) && matches(rule.store(), group.store()) && rule.on().contains(kind)) {
                if (rule.decide() != Decision.RETAIN) {
                    return new GroupDecision(group.store(), group.purpose(), group.copies(), rule.decide(), rule.id(),
                            rule.basis(), null, null, null);
                }
                LocalDate until = retainUntil(group, rule.retainMonths(), rule.clock());
                if (today.isAfter(until)) {
                    return new GroupDecision(group.store(), group.purpose(), group.copies(), Decision.ERASE,
                            rule.id(), "The retention period ended on " + until + ": nothing requires keeping it now.",
                            until.toString(), null, null);
                }
                return new GroupDecision(group.store(), group.purpose(), group.copies(), Decision.RETAIN, rule.id(),
                        rule.basis(), until.toString(), null, null);
            }
        }
        return new GroupDecision(group.store(), group.purpose(), group.copies(), Decision.ERASE, "DEFAULT-ERASE",
                "No rule asks to keep it.", null, null, null);
    }

    /** Today's legal date in India. */
    public static LocalDate today(java.time.Clock clock) {
        return LocalDate.now(clock.withZone(LEGAL_ZONE));
    }

    /** A retention period that ends on 'until' is over at the start of the next day, Indian time. */
    public static java.time.Instant endOf(LocalDate until) {
        return until.plusDays(1).atStartOfDay(LEGAL_ZONE).toInstant();
    }

    /**
     * When the retention period ends, counted from the OLDEST copy in the group (so nothing is kept
     * a day too long, nor erased a day too early).
     * INDIAN_FY_ANNUAL_RETURN: a copy made in Dec 2026 falls in FY 2026-27 (Apr 2026 - Mar 2027),
     * whose annual return is due 31 Dec 2027; 72 months later is 31 Dec 2033.
     */
    public static LocalDate retainUntil(CopyGroup group, int months, RetentionClock clock) {
        LocalDate made = group.oldestCopy().atZone(LEGAL_ZONE).toLocalDate();
        if (clock == RetentionClock.INDIAN_FY_ANNUAL_RETURN) {
            int financialYearEnds = made.getMonthValue() >= 4 ? made.getYear() + 1 : made.getYear();
            return LocalDate.of(financialYearEnds, 12, 31).plusMonths(months);
        }
        return made.plusMonths(months);
    }

    private static boolean matches(String pattern, String value) {
        return pattern == null || pattern.equals("*") || pattern.equals(value);
    }
}
