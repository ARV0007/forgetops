package com.forgetops.subject;

import com.forgetops.crypto.EnvelopeCipher;
import com.forgetops.keyvault.DataKey;
import com.forgetops.keyvault.KeyShreddedException;
import com.forgetops.keyvault.KeyVault;
import com.forgetops.subject.SubjectViews.RawRecordView;
import com.forgetops.subject.SubjectViews.RecordView;
import com.forgetops.subject.SubjectViews.ShredResult;
import com.forgetops.lineage.LineageService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

/**
 * Day 1 core: store personal data so that destroying ONE key makes ALL of that
 * person's data unreadable everywhere it was copied, while everyone else is untouched.
 */
@Service
public class SubjectService {

    /** The store name every encrypted field is registered under in the lineage map. */
    public static final String RECORD_STORE = "postgres.personal_record";

    /** Every person's key is named like this; the vault lets the app touch only these (and sign with the notary's). */
    public static final String KEY_PREFIX = "subject-";

    private final SubjectRepository repository;
    private final KeyVault keyVault;
    private final LineageService lineage;

    public SubjectService(SubjectRepository repository, KeyVault keyVault, LineageService lineage) {
        this.repository = repository;
        this.keyVault = keyVault;
        this.lineage = lineage;
    }

    public Subject register(String externalRef) {
        repository.findByExternalRef(externalRef).ifPresent(existing -> {
            throw new SubjectExceptions.AlreadyExists(externalRef);
        });
        UUID id = UUID.randomUUID();
        String keyName = KEY_PREFIX + id;
        keyVault.createKey(keyName);          // the person's own locker key
        repository.insertSubject(id, externalRef, keyName);
        return require(id);
    }

    public Subject get(UUID id) {
        return require(id);
    }

    public List<Subject> list() {
        return repository.findAll();
    }

    /**
     * Encrypts and stores one field AND gives it a passport, in the same database transaction:
     * either both rows exist or neither does, so no copy is ever stored without a tag.
     */
    @Transactional
    public UUID addRecord(UUID subjectId, String field, String value, String purpose) {
        Subject subject = require(subjectId);
        if (subject.hasBeenShredded()) {
            throw new SubjectExceptions.AlreadyShredded(subjectId);
        }
        UUID recordId = UUID.randomUUID();
        DataKey dataKey = keyVault.generateDataKey(subject.keyName());
        try {
            byte[] ciphertext = EnvelopeCipher.encrypt(
                    dataKey.plaintext(),
                    value.getBytes(StandardCharsets.UTF_8),
                    aad(recordId, subjectId, field));
            repository.insertRecord(new PersonalRecordRow(
                    recordId, subjectId, field, purpose, dataKey.wrapped(), ciphertext, null));
            lineage.recordOriginal(subjectId, RECORD_STORE, recordId.toString(), purpose);
        } finally {
            dataKey.wipe();
        }
        return recordId;
    }

    public List<RecordView> readRecords(UUID subjectId) {
        Subject subject = require(subjectId);
        return repository.findRecords(subjectId).stream()
                // Day 20: forgotten means forgotten, even if an old backup of the vault brought her key back.
                .map(row -> subject.hasBeenShredded() ? unreadable(row) : read(subject, row))
                .toList();
    }

    private static RecordView unreadable(PersonalRecordRow row) {
        return new RecordView(row.id(), row.field(), row.purpose(), false, null,
                "Key destroyed: these bytes can never be decrypted again");
    }

    public List<RawRecordView> rawRecords(UUID subjectId) {
        require(subjectId);
        return repository.findRecords(subjectId).stream()
                .map(row -> new RawRecordView(
                        row.id(),
                        row.field(),
                        row.ciphertext().length,
                        preview(Base64.getEncoder().encodeToString(row.ciphertext())),
                        preview(row.wrappedDek())))
                .toList();
    }

    /**
     * Crypto-shredding: destroy the key, prove it is gone, mark every crypto-shreddable copy
     * (records, backups) as NEUTRALIZED, and report honestly how many copies are STILL LIVE
     * in places a key cannot reach (vectors, memory, caches, logs).
     */
    public ShredResult shred(UUID subjectId) {
        Subject subject = require(subjectId);
        keyVault.destroyKey(subject.keyName());
        Instant shreddedAt = subject.hasBeenShredded() ? subject.shreddedAt() : Instant.now();
        if (!subject.hasBeenShredded()) {
            repository.markShredded(subjectId, shreddedAt);
        }
        boolean keyStillExists = keyVault.keyExists(subject.keyName());
        // Not readRecords: that one refuses by itself now. This is the proof, so it really asks the vault.
        int unreadable = (int) repository.findRecords(subjectId).stream().filter(r -> !read(subject, r).readable()).count();
        int neutralized = keyStillExists ? 0 : lineage.neutralizeCryptoShredded(subjectId);
        int stillLive = lineage.countLive(subjectId);
        return new ShredResult(subjectId, subject.keyName(), keyVault.providerName(), shreddedAt,
                keyStillExists, unreadable, neutralized, stillLive);
    }

    private RecordView read(Subject subject, PersonalRecordRow row) {
        byte[] dataKey = null;
        try {
            dataKey = keyVault.unwrapDataKey(subject.keyName(), row.wrappedDek());
            byte[] plaintext = EnvelopeCipher.decrypt(dataKey, row.ciphertext(), aad(row.id(), row.subjectId(), row.field()));
            return new RecordView(row.id(), row.field(), row.purpose(), true,
                    new String(plaintext, StandardCharsets.UTF_8), null);
        } catch (KeyShreddedException e) {
            return unreadable(row);
        } finally {
            if (dataKey != null) {
                Arrays.fill(dataKey, (byte) 0);
            }
        }
    }

    private Subject require(UUID id) {
        return repository.findById(id).orElseThrow(() -> new SubjectExceptions.NotFound(id));
    }

    /** Binds each ciphertext to its exact row, person and field. */
    static byte[] aad(UUID recordId, UUID subjectId, String field) {
        return (recordId + "|" + subjectId + "|" + field).getBytes(StandardCharsets.UTF_8);
    }

    private static String preview(String s) {
        return s == null ? null : (s.length() <= 24 ? s : s.substring(0, 24) + "...");
    }
}
