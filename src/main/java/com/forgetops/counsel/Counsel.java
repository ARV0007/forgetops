package com.forgetops.counsel;

import com.forgetops.counsel.CounselModel.CopyGroup;
import com.forgetops.counsel.CounselModel.GroupDecision;
import com.forgetops.counsel.CounselModel.LegalHold;
import com.forgetops.counsel.CounselModel.Opinion;
import com.forgetops.counsel.CounselModel.Policy;
import com.forgetops.counsel.CounselModel.RequestKind;
import com.forgetops.lineage.LineageModel.Passport;
import com.forgetops.lineage.LineageService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Counsel's opinion on a request: for every group of her LIVE copies (one store, one purpose),
 * erase, retain, keep or hold, with the rule and the legal basis. Read-only and deterministic:
 * the planner calls it to build the plan, and the final recount calls it again to know which
 * copies are SUPPOSED to remain.
 */
@Service
public class Counsel {

    private final Policy policy;
    private final LineageService lineage;
    private final LegalHoldService holds;
    private final Clock clock;

    @Autowired
    public Counsel(Policy policy, LineageService lineage, LegalHoldService holds) {
        this(policy, lineage, holds, Clock.systemUTC());
    }

    public Counsel(Policy policy, LineageService lineage, LegalHoldService holds, Clock clock) {
        this.policy = policy;
        this.lineage = lineage;
        this.holds = holds;
        this.clock = clock;
    }

    public Opinion opinion(UUID subjectId, RequestKind kind, List<String> purposes) {
        List<String> withdrawn = validate(kind, purposes);
        List<LegalHold> active = holds.active(subjectId);
        LocalDate today = PolicyEngine.today(clock);
        List<GroupDecision> decisions = new ArrayList<>();
        for (CopyGroup group : groups(subjectId)) {
            decisions.add(PolicyEngine.decide(policy, kind, withdrawn, group, active, today));
        }
        return new Opinion(subjectId, kind, withdrawn, policy.version(), policy.sha256(), List.copyOf(decisions));
    }

    public Policy policy() {
        return policy;
    }

    public LegalHoldService holds() {
        return holds;
    }

    /** Known purposes only; a withdrawal must name at least one. Returns them sorted, without repeats. */
    public List<String> validate(RequestKind kind, List<String> purposes) {
        if (kind == null) {
            throw new IllegalArgumentException("Say what kind of request this is: ERASE_ALL or WITHDRAW_PURPOSES");
        }
        List<String> list = purposes == null ? List.of() : purposes.stream().distinct().sorted().toList();
        for (String p : list) {
            if (!policy.purposes().containsKey(p)) {
                throw new IllegalArgumentException("Unknown purpose '" + p + "'. Known: " + policy.purposes().keySet());
            }
        }
        if (kind == RequestKind.WITHDRAW_PURPOSES && list.isEmpty()) {
            throw new IllegalArgumentException("A withdrawal must name the purposes she withdraws");
        }
        return kind == RequestKind.ERASE_ALL ? List.of() : list;
    }

    /** Her LIVE copies grouped by store and purpose, sorted, with the oldest copy of each group. */
    List<CopyGroup> groups(UUID subjectId) {
        Map<String, List<Passport>> byGroup = new TreeMap<>();
        lineage.lineage(subjectId).copiesByStore().forEach((store, copies) -> copies.stream()
                .filter(Passport::isLive)
                .forEach(p -> byGroup.computeIfAbsent(store + "\u0000" + p.purpose(), k -> new ArrayList<>()).add(p)));
        List<CopyGroup> out = new ArrayList<>();
        byGroup.forEach((key, copies) -> {
            Passport first = copies.getFirst();
            Instant oldest = copies.stream().map(Passport::createdAt).min(Comparator.naturalOrder()).orElse(Instant.EPOCH);
            out.add(new CopyGroup(first.store(), first.purpose(), copies.size(), oldest));
        });
        return out;
    }
}
