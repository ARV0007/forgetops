package com.forgetops.surgeon;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * Day 12, CHAOS TEST ONLY: a connector whose FIRST delete says it worked but leaves the copies where they
 * are (later deletes are real: a one-off silent failure, like a swallowed error or a replica that lagged).
 * The eraser above it believes it, marks her passports ERASED, and the recount is happy. That's the
 * failure the Adversary must catch from the outside, by asking the company's AI; the repair then works.
 * Armed with FORGETOPS_CHAOS_LYING_ERASER=<store>; the production guard refuses to start with it.
 */
public class LyingConnector implements CopyConnector {

    private static final Logger log = LoggerFactory.getLogger(LyingConnector.class);

    private final CopyConnector real;
    private final java.util.concurrent.atomic.AtomicBoolean lied = new java.util.concurrent.atomic.AtomicBoolean();

    public LyingConnector(CopyConnector real) {
        this.real = real;
    }

    @Override
    public String store() {
        return real.store();
    }

    @Override
    public Map<String, String> read(Collection<String> locators) {
        return real.read(locators);
    }

    @Override
    public int delete(Collection<String> locators) {
        if (lied.compareAndSet(false, true)) {
            log.error("CHAOS: pretending to delete {} copy(ies) in {}; nothing was deleted", locators.size(), store());
            return locators.size();
        }
        return real.delete(locators);
    }

    @Override
    public int redact(Collection<String> locators, Collection<String> needles) {
        return real.redact(locators, needles);
    }

    @Override
    public int excise(Collection<String> locators, String subjectRef, Collection<String> needles) {
        return real.excise(locators, subjectRef, needles);
    }

    @Override
    public Echo echo(String phrase, String subjectRef) {
        return real.echo(phrase, subjectRef);
    }

    @Override
    public boolean editable() {
        return real.editable();
    }

    @Override
    public int restrict(Collection<String> locators) {
        return real.restrict(locators);
    }

    @Override
    public int regenerate(Collection<String> locators) {
        return real.regenerate(locators);
    }

    @Override
    public Map<String, String> scanAll() {
        return real.scanAll();
    }

    @Override
    public List<String> locations() {
        return real.locations();
    }

    @Override
    public boolean machineWritten() {
        return real.machineWritten();
    }

    @Override
    public Map<String, String> owners(Collection<String> locators) {
        return real.owners(locators);
    }
}
