package com.forgetops.company;

import com.forgetops.company.ReturnsRepository.ReturnRequest;
import com.forgetops.surgeon.CopyConnector;
import com.forgetops.surgeon.Redaction;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/** Day 17: erasing at the returns desk ("return:{id}"). The outbox holds ids only and belongs to this store. */
@Component
public class ReturnsConnector implements CopyConnector {

    private static final String PREFIX = "return:";
    private final ReturnsRepository repo;

    public ReturnsConnector(ReturnsRepository repo) {
        this.repo = repo;
    }

    @Override
    public String store() {
        return ReturnsDesk.STORE;
    }

    @Override
    public List<String> locations() {
        return List.of("table:company_return_request", "table:company_outbox");
    }

    @Override
    public Map<String, String> scanAll() {
        return by(repo.all(), ReturnRequest::text);
    }

    @Override
    public Map<String, String> read(Collection<String> locators) {
        return by(find(locators), ReturnRequest::text);
    }

    @Override
    public Map<String, String> owners(Collection<String> locators) {
        return by(find(locators), ReturnRequest::customerRef);
    }

    @Override
    public int delete(Collection<String> locators) {
        return repo.delete(find(locators).stream().map(ReturnRequest::id).toList());
    }

    @Override
    public int redact(Collection<String> locators, Collection<String> needles) {
        int changed = 0;
        for (ReturnRequest r : find(locators)) {
            ReturnRequest cut = new ReturnRequest(r.id(), r.customerRef(), r.orderRef(),
                    Redaction.redact(r.reason(), needles), Redaction.redact(r.pickupAddress(), needles));
            if (!cut.equals(r)) {
                repo.update(cut);
                changed++;
            }
        }
        return changed;
    }

    private List<ReturnRequest> find(Collection<String> locators) {
        Set<UUID> wanted = new HashSet<>(CompanyConnectors.ids(locators, PREFIX));
        return repo.all().stream().filter(r -> wanted.contains(r.id())).toList();
    }

    private static Map<String, String> by(List<ReturnRequest> rows, Function<ReturnRequest, String> value) {
        Map<String, String> out = new LinkedHashMap<>();
        rows.forEach(r -> out.put(PREFIX + r.id(), value.apply(r)));
        return out;
    }
}
