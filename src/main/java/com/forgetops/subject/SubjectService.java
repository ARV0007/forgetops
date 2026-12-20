package com.forgetops.subject;

import com.forgetops.crypto.EnvelopeCipher;
import com.forgetops.keyvault.DataKey;
import com.forgetops.keyvault.KeyShreddedException;
import com.forgetops.keyvault.KeyVault;
import com.forgetops.subject.SubjectViews.RawRecordView;
import com.forgetops.subject.SubjectViews.RecordView;
import com.forgetops.subject.SubjectViews.ShredResult;
import org.springframework.stereotype.Service;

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

    private final SubjectRepository repository;
    private final KeyVault keyVault;

    public SubjectService(SubjectRepository repository, KeyVault keyVault) {
        this.repository = repository;
        this.keyVault = keyVault;
    }

    public Subject register(String externalRef) {
        repository.findByExternalRef(externalRef).ifPresent(existing -> {
            throw new SubjectExceptions.AlreadyExists(externalRef);
        });
        UUID id = UUID.randomUUID();
        String keyName = "subject-" + id;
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

    public UUID addRecord(UUID subjectId, String field, String value, String purpose) {
        Subject subject = require(subjectId);
        if (subject.isShredded()) {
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
        } finally {
            dataKey.wipe();
        }
        return recordId;
    }

    public List<RecordView> readRecords(UUID subjectId) {
        Subject subject = require(subjectId);
        return repository.findRecords(subjectId).stream()
                .map(row -> read(subject, row))
                .toList();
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

    /** Crypto-shredding: destroy the key, then prove the key is gone and count what became unreadable. */
    public ShredResult shred(UUID subjectId) {
        Subject subject = require(subjectId);
        keyVault.destroyKey(subject.keyName());
        Instant shreddedAt = subject.isShredded() ? subject.shreddedAt() : Instant.now();
        if (!subject.isShredded()) {
            repository.markShredded(subjectId, shreddedAt);
        }
        boolean keyStillExists = keyVault.keyExists(subject.keyName());
        int unreadable = (int) readRecords(subjectId).stream().filter(r -> !r.readable()).count();
        return new ShredResult(subjectId, subject.keyName(), keyVault.providerName(), shreddedAt,
                keyStillExists, unreadable);
    }

    private RecordView read(Subject subject, PersonalRecordRow row) {
        byte[] dataKey = null;
        try {
            dataKey = keyVault.unwrapDataKey(subject.keyName(), row.wrappedDek());
            byte[] plaintext = EnvelopeCipher.decrypt(dataKey, row.ciphertext(), aad(row.id(), row.subjectId(), row.field()));
            return new RecordView(row.id(), row.field(), row.purpose(), true,
                    new String(plaintext, StandardCharsets.UTF_8), null);
        } catch (KeyShreddedException e) {
            return new RecordView(row.id(), row.field(), row.purpose(), false, null,
                    "Key destroyed: these bytes can never be decrypted again");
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
