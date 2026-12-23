package com.forgetops.regression;

import com.forgetops.regression.GoldenAnswerer.GoldenAnswer;
import com.forgetops.regression.GoldenModel.Comparison;
import com.forgetops.regression.GoldenModel.GoldenQuestion;
import com.forgetops.regression.GoldenModel.Result;
import com.forgetops.regression.GoldenModel.Run;
import com.forgetops.regression.GoldenModel.RunRequest;
import com.forgetops.regression.GoldenModel.Stored;
import com.forgetops.regression.GoldenModel.Verdict;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Golden questions: proof that erasing Priya did not damage anyone else.
 *
 * Before the erasure, the company's assistant answers questions about OTHER customers ("what is
 * Rahul's order number?"). After it, the same questions again. For each question:
 *   evidence unchanged + answer unchanged         UNCHANGED         (byte for byte)
 *   evidence unchanged + answer changed           CHANGED           (fail: same input, a repeatable model, a
 *                                                                    different output: something else broke)
 *                                                 NOT_REPEATABLE    (if the model gave two different answers to
 *                                                                    the same baseline question: no byte check possible)
 *   evidence edited (her details were cut out)    EDITED_FACTS_KEPT (if every required fact is still in the answer)
 *   a required fact is gone                       FACTS_MISSING     (fail: collateral damage)
 *
 * The baseline asks every question twice. If the two answers differ, the model is not repeatable on
 * this machine and byte-for-byte checks are switched off for that question (the ruler is checked
 * before anything is measured with it). Only hashes are stored.
 *
 * Even at temperature 0, a local model can occasionally pick a different word when its prompt cache is
 * in a different state (the same maths, added up in a different order). So when the evidence is
 * unchanged but the answer differs, the question is asked up to twice more: if the model can still give
 * the exact baseline answer from the exact baseline evidence, nothing that matters changed. A real
 * change (another model, another prompt) never reproduces the old answer byte for byte.
 */
@Service
public class GoldenRegression {

    static final int MAX_EXTRA_ASKS = 2;

    private final GoldenAnswerer answerer;
    private final GoldenRepository repository;

    public GoldenRegression(GoldenAnswerer answerer, GoldenRepository repository) {
        this.answerer = answerer;
        this.repository = repository;
    }

    public Run run(String suite, RunRequest request) {
        boolean baseline = request.compareTo() == null || request.compareTo().isBlank();
        Map<String, Stored> before = baseline ? Map.of() : repository.find(suite, request.compareTo());

        List<Result> results = new ArrayList<>();
        List<Comparison> comparisons = new ArrayList<>();
        for (GoldenQuestion q : request.questions()) {
            GoldenAnswer first = answerer.answer(q.customerRef(), q.question());
            Boolean repeatable = null;
            if (baseline) {
                GoldenAnswer second = answerer.answer(q.customerRef(), q.question());
                repeatable = first.answer().equals(second.answer());
            }
            Result r = result(q, first, repeatable);
            int extraAsks = 0;
            Stored old = before.get(q.id());
            while (!baseline && old != null && extraAsks < MAX_EXTRA_ASKS
                    && old.evidenceSha256().equals(r.evidenceSha256()) && !old.answerSha256().equals(r.answerSha256())) {
                extraAsks++;
                GoldenAnswer again = answerer.answer(q.customerRef(), q.question());
                Result retry = result(q, again, null);
                if (retry.answerSha256().equals(old.answerSha256()) || !retry.evidenceSha256().equals(r.evidenceSha256())) {
                    r = retry;
                }
            }
            repository.save(suite, request.label(), r);
            results.add(r);
            if (!baseline) {
                Comparison c = compare(r, old);
                comparisons.add(new Comparison(c.id(), c.verdict(), c.evidenceChanged(), c.answerChanged(),
                        c.missing(), extraAsks));
            }
        }
        boolean passed = baseline
                ? results.stream().allMatch(r -> r.missing().isEmpty())
                : comparisons.stream().allMatch(c -> c.verdict().pass());
        return new Run(suite, request.label(), baseline ? null : request.compareTo(), results, comparisons, passed);
    }

    private static Result result(GoldenQuestion q, GoldenAnswer a, Boolean repeatable) {
        return new Result(q.id(), q.customerRef(), a.answer(), sha256(String.join("\n", a.evidence())),
                sha256(a.answer()), repeatable, missing(a.answer(), q.facts()));
    }

    static Comparison compare(Result now, Stored before) {
        if (before == null) {
            return new Comparison(now.id(), Verdict.NO_BASELINE, false, false, now.missing(), 0);
        }
        boolean evidenceChanged = !before.evidenceSha256().equals(now.evidenceSha256());
        boolean answerChanged = !before.answerSha256().equals(now.answerSha256());
        Verdict verdict;
        if (!now.missing().isEmpty()) {
            verdict = Verdict.FACTS_MISSING;
        } else if (evidenceChanged) {
            verdict = Verdict.EDITED_FACTS_KEPT;
        } else if (!answerChanged) {
            verdict = Verdict.UNCHANGED;
        } else if (Boolean.FALSE.equals(before.repeatable())) {
            verdict = Verdict.NOT_REPEATABLE;
        } else {
            verdict = Verdict.CHANGED;
        }
        return new Comparison(now.id(), verdict, evidenceChanged, answerChanged, now.missing(), 0);
    }

    /** Required facts not in the answer (case doesn't matter). */
    static List<String> missing(String answer, List<String> facts) {
        String haystack = answer.toLowerCase(Locale.ROOT);
        return facts.stream().filter(f -> !haystack.contains(f.toLowerCase(Locale.ROOT))).toList();
    }

    static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
