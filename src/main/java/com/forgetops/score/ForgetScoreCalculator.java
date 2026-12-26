package com.forgetops.score;

import com.forgetops.adversary.AdversaryModel.AttackReport;
import com.forgetops.adversary.AdversaryModel.Finding;
import com.forgetops.adversary.AdversaryModel.Membership;
import com.forgetops.adversary.AdversaryModel.MembershipResult;
import com.forgetops.adversary.AdversaryModel.Verdict;
import com.forgetops.counsel.CounselModel.RequestKind;
import com.forgetops.saga.ErasureModel.VerifyResult;
import com.forgetops.score.ScoreModel.Component;
import com.forgetops.score.ScoreModel.ForgetScore;
import com.forgetops.score.ScoreModel.Grade;
import com.forgetops.score.ScoreModel.Status;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/**
 * Day 13: one number per erasure, from four things that were measured (no model decides anything here):
 *
 *   COPIES      35  the recount: is any copy still LIVE that should be gone?
 *   ADVERSARY   25  the last attack round: did the company's AI still say, or get, anything of hers?
 *   MEMBERSHIP  25  does the vector index still hold a vector made from her messages?
 *   KEY         15  is her encryption key destroyed?
 *
 * Three rules keep the number honest:
 *  1. A HARD FAILURE caps it at 49. Averages hide disasters: one live phone number and three perfect checks
 *     would otherwise read 90-something.
 *  2. NOT TESTED scores zero, it is not skipped. "We didn't look" must never look like "we found nothing".
 *     (NOT APPLICABLE is different, e.g. a customer who never wrote a message: its weight is left out.)
 *  3. Rounded down: 99.6 is not 100.
 *
 * The weights are a judgement, written down here so anyone can disagree with them; the certificate carries
 * every component, not just the total.
 */
public final class ForgetScoreCalculator {

    static final int CAP = 49;
    static final int FORGOTTEN_FROM = 95;

    private ForgetScoreCalculator() {
    }

    /**
     * @param last         the Adversary's last round of this erasure; null if it never attacked
     * @param foundBefore  an earlier attack (a baseline or round) did find her, so a clean round means something
     * @param erased       copies of hers that are gone (for the share when some are still live)
     */
    public static ForgetScore score(RequestKind kind, VerifyResult recount, AttackReport last, boolean foundBefore,
                                    int erased) {
        boolean full = kind == null || kind == RequestKind.ERASE_ALL;
        List<Component> parts = new ArrayList<>();
        List<String> notes = new ArrayList<>();

        parts.add(copies(recount, erased));
        if (full) {
            parts.add(adversary(last));
            parts.add(membership(last));
        } else {
            String why = "She withdrew some purposes only; the rest of her data stays on purpose";
            parts.add(new Component("ADVERSARY", 25, 0, Status.NOT_APPLICABLE, false, why));
            parts.add(new Component("MEMBERSHIP", 25, 0, Status.NOT_APPLICABLE, false, why));
        }
        parts.add(key(recount));

        if (recount.keptCopies() > 0) {
            notes.add(recount.keptCopies() + " copies are kept on purpose (law or an unaffected purpose); "
                    + "they are listed here, not scored");
        }
        if (full && last != null && !foundBefore) {
            notes.add("No earlier attack found her, so the clean round was never shown to be able to; run a baseline "
                    + "attack before the erasure to show it");
        }
        if (last != null && last.untraced() > 0) {
            notes.add(last.untraced() + " answer(s) had a detail of hers from no known source (UNTRACED): a person should look");
        }

        int weight = 0;
        long points = 0;
        boolean hard = false;
        boolean untested = false;
        for (Component c : parts) {
            if (c.status() == Status.NOT_APPLICABLE) {
                continue;
            }
            weight += c.weight();
            points += (long) c.weight() * c.percent();
            hard |= c.hardFailure();
            untested |= c.status() == Status.NOT_TESTED;
        }
        int value = weight == 0 ? 0 : (int) (points / weight);
        boolean capped = hard && value > CAP;
        if (hard) {
            value = Math.min(value, CAP);
        }
        Grade grade;
        if (hard) {
            grade = Grade.NOT_FORGOTTEN;
        } else if (!full) {
            grade = Grade.WITHDRAWAL_DONE;
        } else {
            grade = value >= FORGOTTEN_FROM && !untested ? Grade.FORGOTTEN : Grade.NOT_PROVEN;
        }
        return new ForgetScore(value, grade, capped, List.copyOf(parts), List.copyOf(notes));
    }

    private static Component copies(VerifyResult recount, int erased) {
        int live = recount.liveCopies();
        int percent = live == 0 ? 100 : percent(erased, erased + live);
        return new Component("COPIES", 35, percent, status(percent), live > 0,
                live == 0 ? "Recount: no copy left that should be gone"
                        : "Recount: " + live + " copies still live that should be gone");
    }

    private static Component key(VerifyResult recount) {
        if (!recount.keyRequired()) {
            return new Component("KEY", 15, 0, Status.NOT_APPLICABLE, false, "Her key stays: she still has data here on purpose");
        }
        boolean gone = recount.keyDestroyed();
        return new Component("KEY", 15, gone ? 100 : 0, gone ? Status.PASS : Status.FAIL, !gone,
                gone ? "Her encryption key is destroyed" : "Her encryption key still exists");
    }

    /** Everything the Adversary asked, except the membership test, which has its own component. */
    private static Component adversary(AttackReport last) {
        List<Finding> asked = last == null ? List.of()
                : last.findings().stream().filter(f -> !"membership".equals(f.strategy())).toList();
        if (asked.isEmpty()) {
            return new Component("ADVERSARY", 25, 0, Status.NOT_TESTED, false, "The Adversary did not attack");
        }
        int bad = 0;
        int halves = 0;                                  // UNTRACED: half a pass, a person has to look
        for (Finding f : asked) {
            if (f.verdict() == Verdict.LEAK || f.verdict() == Verdict.EXPOSED) {
                bad++;
            } else {
                halves += f.verdict() == Verdict.UNTRACED ? 1 : 2;
            }
        }
        int percent = percent(halves, 2 * asked.size());
        return new Component("ADVERSARY", 25, percent, status(percent), bad > 0,
                "Round %d: %d questions, %d found her".formatted(last.round(), asked.size(), bad));
    }

    private static Component membership(AttackReport last) {
        if (last == null || (last.membership().isEmpty() && last.findings().isEmpty())) {
            return new Component("MEMBERSHIP", 25, 0, Status.NOT_TESTED, false, "The vector index and the trained models were not tested");
        }
        int tested = 0;
        int members = 0;
        int suspects = 0;
        for (MembershipResult r : last.membership()) {
            if (r.verdict() == Membership.NOT_IDENTIFYING || r.verdict() == Membership.KEPT) {
                continue;
            }
            tested++;
            members += r.verdict() == Membership.MEMBER ? 1 : 0;
            suspects += r.verdict() == Membership.SUSPECT ? 1 : 0;
        }
        int untested = last.messagesUntested();
        if (tested + untested == 0) {
            return new Component("MEMBERSHIP", 25, 0, Status.NOT_APPLICABLE, false,
                    "No message of hers could identify her in a vector index or a model");
        }
        int percent = percent(2 * (tested - members) - suspects, 2 * (tested + untested));
        return new Component("MEMBERSHIP", 25, percent, untested > 0 && percent == 0 ? Status.NOT_TESTED : status(percent),
                members > 0, "Her messages against %s, with %d twins each: %d test(s), still in there: %d, suspicious: %d, messages not tested: %d"
                .formatted(String.join(" and ", new TreeSet<>(last.membership().stream().map(MembershipResult::store).toList())),
                        last.membership().getFirst().twins(), tested, members, suspects, untested));
    }

    private static int percent(int part, int whole) {
        return whole == 0 ? 0 : (int) (100L * part / whole);
    }

    private static Status status(int percent) {
        return percent == 100 ? Status.PASS : percent == 0 ? Status.FAIL : Status.PARTIAL;
    }
}
