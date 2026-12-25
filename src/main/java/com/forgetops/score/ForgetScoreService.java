package com.forgetops.score;

import com.forgetops.adversary.AdversaryModel.AttackReport;
import com.forgetops.adversary.AdversaryModel.ReportKind;
import com.forgetops.adversary.AttackRepository;
import com.forgetops.evidence.EvidenceLocker;
import com.forgetops.lineage.LineageModel.Passport;
import com.forgetops.lineage.LineageService;
import com.forgetops.saga.ErasureModel.VerifyResult;
import com.forgetops.score.ScoreModel.Certificate;
import com.forgetops.score.ScoreModel.Component;
import com.forgetops.score.ScoreModel.ForgetScore;
import com.forgetops.score.ScoreModel.ScoreRequest;
import com.forgetops.score.ScoreModel.ScoreSummary;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Day 13: gathers what was measured, scores it, and writes one certificate body per erasure run.
 *
 * The body is canonical JSON: keys sorted, no spaces, only strings, whole numbers, booleans, lists and
 * objects (no decimals, whose spelling differs between languages). The same facts always give the same
 * bytes, so the SHA-256 can be recomputed anywhere. Day 14 signs that hash; until then it is UNSIGNED.
 * It holds no personal data: ids, counts, store names, verdicts.
 */
@Service
public class ForgetScoreService {

    static final String FORMAT = "forgetops-certificate/1";
    private static final Logger log = LoggerFactory.getLogger(ForgetScoreService.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final AttackRepository attacks;
    private final LineageService lineage;
    private final CertificateRepository certificates;

    public ForgetScoreService(AttackRepository attacks, LineageService lineage, CertificateRepository certificates) {
        this.attacks = attacks;
        this.lineage = lineage;
        this.certificates = certificates;
    }

    /** Idempotent: the same erasure run always gets the same certificate. */
    public ScoreSummary certify(ScoreRequest request) {
        Optional<Certificate> already = certificates.findByRun(request.runId());
        if (already.isPresent()) {
            return summary(already.get());
        }
        List<AttackReport> hers = attacks.findBySubject(request.subjectId());         // newest first
        List<AttackReport> rounds = hers.stream()
                .filter(r -> r.kind() == ReportKind.ERASURE && request.workflowId().equals(r.workflowId())).toList();
        AttackReport last = rounds.isEmpty() ? null : rounds.getFirst();
        boolean foundBefore = hers.stream().anyMatch(r -> r != last && "LEAKED".equals(r.verdict()));
        int erased = (int) lineage.lineage(request.subjectId()).copiesByStore().entrySet().stream()
                .filter(e -> !EvidenceLocker.STORE.equals(e.getKey()))                // our own notes about her
                .flatMap(e -> e.getValue().stream()).filter(p -> !p.isLive()).map(Passport::locator).distinct().count();

        ForgetScore score = ForgetScoreCalculator.score(request.kind(), request.verification(), last, foundBefore, erased);
        UUID id = UUID.randomUUID();
        String issuedAt = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
        String body = JSON.writeValueAsString(body(id, issuedAt, request, score, rounds, foundBefore, erased));
        Certificate certificate = new Certificate(id, request.subjectId(), request.workflowId(), request.runId(),
                score.value(), score.grade().name(), body, sha256(body), null, issuedAt);
        if (!certificates.insert(certificate)) {
            return summary(certificates.findByRun(request.runId()).orElseThrow());    // another attempt was faster
        }
        log.info("Forget Score for {}: {} {} (certificate {}, unsigned)", request.subjectId(), score.value(),
                score.grade(), id);
        return summary(certificate);
    }

    public List<Certificate> certificates(UUID subjectId) {
        return certificates.findBySubject(subjectId);
    }

    private static Map<String, Object> body(UUID id, String issuedAt, ScoreRequest r, ForgetScore score,
                                            List<AttackReport> rounds, boolean foundBefore, int erased) {
        VerifyResult v = r.verification();
        List<Object> components = new ArrayList<>();
        for (Component c : score.components()) {
            components.add(new TreeMap<>(Map.of("name", c.name(), "weight", c.weight(), "percent", c.percent(),
                    "status", c.status().name(), "hardFailure", c.hardFailure(), "detail", c.detail())));
        }
        Map<String, Object> scoreBody = new TreeMap<>(Map.of("value", score.value(), "grade", score.grade().name(),
                "cappedByHardFailure", score.capped(), "components", components, "notes", score.notes()));
        Map<String, Object> request = new TreeMap<>(Map.of("kind", String.valueOf(r.kind()),
                "purposes", r.purposes() == null ? List.of() : r.purposes()));
        Map<String, Object> copies = new TreeMap<>(Map.of("erased", erased, "stillLive", v.liveCopies(),
                "keptOnPurpose", v.keptByStore() == null ? new TreeMap<>() : new TreeMap<>(v.keptByStore())));
        Map<String, Object> attack = new TreeMap<>(Map.of("rounds", rounds.size(), "foundHerEarlier", foundBefore,
                "reports", rounds.reversed().stream().map(a -> a.id().toString()).toList()));
        Map<String, Object> body = new TreeMap<>();
        body.put("format", FORMAT);
        body.put("certificateId", id.toString());
        body.put("subjectId", r.subjectId().toString());
        body.put("workflowId", r.workflowId());
        body.put("runId", r.runId());
        body.put("request", request);
        body.put("outcome", r.state());
        body.put("startedAt", r.startedAt());
        body.put("issuedAt", issuedAt);
        body.put("score", scoreBody);
        body.put("copies", copies);
        body.put("keyDestroyed", v.keyDestroyed());
        body.put("adversary", attack);
        return body;
    }

    private static ScoreSummary summary(Certificate c) {
        return new ScoreSummary(c.score(), c.grade(), c.id(), c.bodySha256());
    }

    static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
