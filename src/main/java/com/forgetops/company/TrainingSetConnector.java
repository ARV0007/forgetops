package com.forgetops.company;

import com.forgetops.company.IntentModelRepository.TrainingRow;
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

/** Day 16: the training rows ("row:{id}"). After any change here, the model must be brought in line (UnlearnModelStep). */
@Component
public class TrainingSetConnector implements CopyConnector {

    private static final String PREFIX = "row:";
    private final IntentModelRepository repo;
    private final IntentModelService model;

    public TrainingSetConnector(IntentModelRepository repo, IntentModelService model) {
        this.repo = repo;
        this.model = model;
    }

    @Override
    public String store() {
        return IntentModelService.STORE_TRAINING;
    }

    /** The weights are covered by UnlearnModelStep, and opt-outs are keyed fingerprints. */
    @Override
    public List<String> locations() {
        return List.of("table:company_training_example", "table:company_training_optout", "table:company_model_checkpoint");
    }

    @Override
    public Map<String, String> scanAll() {
        return by(repo.rows(), TrainingRow::text);
    }

    @Override
    public Map<String, String> read(Collection<String> locators) {
        return by(find(locators), TrainingRow::text);
    }

    @Override
    public Map<String, String> owners(Collection<String> locators) {
        return by(find(locators), TrainingRow::customerRef);
    }

    /** Opt out first, then delete: her messages may still be in the chat history (a withdrawal), and tonight's run would copy them again. */
    @Override
    public int delete(Collection<String> locators) {
        List<TrainingRow> rows = find(locators);
        rows.stream().map(TrainingRow::customerRef).distinct().forEach(model::optOut);
        return repo.delete(rows.stream().map(TrainingRow::id).toList());
    }

    /** Someone else's message that mentions her: only her details go. */
    @Override
    public int redact(Collection<String> locators, Collection<String> needles) {
        int changed = 0;
        for (TrainingRow r : find(locators)) {
            String text = Redaction.redact(r.text(), needles);
            if (!text.equals(r.text())) {
                repo.updateText(r.id(), text);
                changed++;
            }
        }
        return changed;
    }

    private List<TrainingRow> find(Collection<String> locators) {
        Set<UUID> wanted = new HashSet<>(CompanyConnectors.ids(locators, PREFIX));
        return repo.rows().stream().filter(r -> wanted.contains(r.id())).toList();
    }

    private static Map<String, String> by(List<TrainingRow> rows, Function<TrainingRow, String> value) {
        Map<String, String> out = new LinkedHashMap<>();
        rows.forEach(r -> out.put(PREFIX + r.id(), value.apply(r)));
        return out;
    }
}
