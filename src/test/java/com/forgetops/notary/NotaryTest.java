package com.forgetops.notary;

import com.forgetops.notary.NotaryModel.Audit;
import com.forgetops.notary.NotaryModel.Consistency;
import com.forgetops.notary.NotaryModel.LogEntry;
import com.forgetops.notary.NotaryModel.NotarySummary;
import com.forgetops.notary.NotaryModel.Receipt;
import com.forgetops.notary.NotaryModel.TreeHead;
import com.forgetops.score.ScoreModel.Certificate;
import com.forgetops.testsupport.Fakes.FakeCertificateRepository;
import com.forgetops.testsupport.Fakes.FakeNotaryRepository;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Day 14: signing, logging, proving, and catching someone who edits the database directly. */
class NotaryTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final InMemoryNotarySigner signer = new InMemoryNotarySigner();
    private final FakeNotaryRepository repo = new FakeNotaryRepository();
    private final FakeCertificateRepository certificates = new FakeCertificateRepository();
    private final Notary notary = new Notary(signer, repo, certificates);
    @TempDir
    Path tmp;

    @Test
    void aCertificateIsSignedAndLoggedOnceHoweverOftenItIsAsked() {
        UUID id = issue(98);
        NotarySummary first = notary.notarize(id);
        NotarySummary again = notary.notarize(id);

        assertThat(first.leafIndex()).isZero();
        assertThat(again).isEqualTo(first);
        assertThat(repo.entries).hasSize(1);
        Certificate c = certificates.find(id).orElseThrow();
        assertThat(Ed25519.verify(repo.keys.getFirst().publicKey(), c.body().getBytes(StandardCharsets.UTF_8), c.signature())).isTrue();
        assertThat(Ed25519.verify(repo.keys.getFirst().publicKey(), c.body().replace("98", "99").getBytes(StandardCharsets.UTF_8),
                c.signature())).isFalse();
        assertThat(notary.audit().ok()).isTrue();
    }

    @Test
    void oldReceiptsStayValidAfterTheKeyChangesAndTheAuditSaysSo() {
        UUID old = issue(100);
        notary.notarize(old);
        signer.rotate();
        notary.notarize(issue(97));

        Receipt r = notary.receipt(old);
        assertThat(r.key().keyId()).isNotEqualTo(r.headKey().keyId());          // signed then, proven now
        assertThat(MerkleTree.verifyInclusion(r.leafIndex(), r.head().treeSize(), MerkleTree.unhex(r.leafHash()),
                r.inclusionProof().stream().map(MerkleTree::unhex).toList(), MerkleTree.unhex(r.head().rootHash()))).isTrue();
        Audit audit = notary.audit();
        assertThat(audit.ok()).as("%s", audit.problems()).isTrue();
        assertThat(audit.warnings()).singleElement().asString().startsWith("2 signature(s) by " + r.key().keyId());
    }

    @Test
    void certificatesIssuedWhileTheVaultWasDownAreSignedLater() {
        issue(100);
        UUID second = issue(90);
        assertThatThrownBy(() -> notary.receipt(second)).isInstanceOf(Notary.NotLoggedYet.class);
        assertThat(notary.audit().unsignedCertificates()).isEqualTo(2);
        assertThat(notary.notarizePending()).isEqualTo(2);
        assertThat(notary.notarizePending()).isZero();
        assertThat(notary.receipt(second).leafIndex()).isEqualTo(1);
    }

    @Test
    void aCertificateChangedBeforeSigningIsNotSigned() {
        UUID id = issue(40);
        tamper(id, c -> c.body().replace("40", "99"), null);
        assertThatThrownBy(() -> notary.notarize(id)).hasMessageContaining("not signing it");
        assertThat(repo.entries).isEmpty();
    }

    @Test
    void theAuditCatchesEveryEditMadeBehindTheApplicationsBack() {
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            ids.add(issue(40 + i));
            notary.notarize(ids.getLast());
        }
        assertThat(notary.audit().ok()).isTrue();

        // 1. a better score, body only
        Certificate original = certificates.find(ids.get(2)).orElseThrow();
        tamper(ids.get(2), c -> c.body().replace("42", "100"), null);
        assertThat(notary.audit().problems()).anyMatch(p -> p.contains("the body was changed"));
        // 2. ...with the hash recomputed to match
        tamper(ids.get(2), Certificate::body, "recompute");
        assertThat(notary.audit().problems()).noneMatch(p -> p.contains("the body was changed"))
                .anyMatch(p -> p.contains("signature does not match the body")).anyMatch(p -> p.contains("not the one that was logged"));
        certificates.saved.replaceAll(c -> c.id().equals(original.id()) ? original : c);
        assertThat(notary.audit().ok()).isTrue();

        // 3. an entry removed and the rest renumbered
        List<LogEntry> before = List.copyOf(repo.entries);
        repo.entries.remove(1);
        repo.entries.replaceAll(e -> e.index() > 1 ? new LogEntry(e.index() - 1, e.certificateId(), e.leafInput(), e.leafHash()) : e);
        assertThat(notary.audit().problems()).anyMatch(p -> p.contains("signed but not in the log"))
                .anyMatch(p -> p.contains("the log now has only 4 entries"))
                .anyMatch(p -> p.startsWith("Head 2: the log's entries no longer give this root"));
        repo.entries.clear();
        repo.entries.addAll(before);

        // 4. a head edited
        TreeHead h = repo.heads.get(3);
        repo.heads.set(3, new TreeHead(h.treeSize(), "00".repeat(32), h.signedAt(), h.note(), h.signature(), h.keyId()));
        assertThat(notary.audit().problems()).anyMatch(p -> p.startsWith("Head 4: the signature does not match"));
    }

    @Test
    void aLogReSignedWithAForgersOwnKeyIsInternallyPerfectButTheVaultDisownsIt() {
        notary.notarize(issue(49));
        assertThat(notary.audit().warnings()).isEmpty();
        UUID nicer = issue(100);                                          // database access, but not the vault's key
        certificates.saved.removeFirst();
        repo.entries.clear();
        repo.heads.clear();
        repo.keys.clear();
        InMemoryNotarySigner forger = new InMemoryNotarySigner();
        new Notary(forger, repo, certificates).notarize(nicer);

        Audit audit = notary.audit();
        assertThat(audit.problems()).isEmpty();
        assertThat(audit.warnings()).singleElement().asString()
                .contains(forger.currentKeyId()).contains("not the vault's current key " + signer.currentKeyId());
    }

    @Test
    void aWholeNewLogSignedWithTheRealKeyPassesTheAuditButNotAHeadSavedOutside() {
        UUID embarrassing = issue(49);
        notary.notarize(embarrassing);
        notary.notarize(issue(100));
        TreeHead saved = notary.head();                                   // what a customer or auditor kept

        // The company controls the database AND the key: it rebuilds the log without the bad certificate.
        certificates.saved.removeIf(c -> c.id().equals(embarrassing));
        List<Certificate> rest = List.copyOf(certificates.saved);
        certificates.saved.clear();
        rest.forEach(c -> certificates.saved.add(new Certificate(c.id(), c.subjectId(), c.workflowId(), c.runId(),
                c.score(), c.grade(), c.body(), c.bodySha256(), null, null, c.issuedAt())));
        repo.entries.clear();
        repo.heads.clear();
        notary.notarizePending();
        notary.notarize(issue(100));
        notary.notarize(issue(100));

        assertThat(notary.audit().ok()).isTrue();                         // everything inside agrees with itself
        Consistency c = notary.consistency(2, 3);
        assertThat(c.first().rootHash()).isNotEqualTo(saved.rootHash());  // ...but not with the saved head
    }

    @Test
    void theOfflinePythonVerifierAgreesAndRejectsForgeries() throws Exception {
        assumeTrue(run("python3", "--version").code() == 0, "python3 is needed for this test");
        for (int i = 0; i < 6; i++) {
            notary.notarize(issue(90 + i));
        }
        TreeHead saved = repo.heads.get(2);
        Receipt r = notary.receipt(certificates.saved.get(4).id());
        Path file = tmp.resolve("receipt.json");
        Files.writeString(file, JSON.writeValueAsString(r));
        assertThat(verifier("receipt", file.toString(), "--key", r.key().keyId()).out()).contains("VALID").doesNotContain("FAIL");
        assertThat(verifier("receipt", file.toString(), "--key", "ed25519:somebody-else").code()).isEqualTo(1);

        Files.writeString(file, JSON.writeValueAsString(r).replace("\\\"value\\\":94", "\\\"value\\\":99"));
        assertThat(verifier("receipt", file.toString()).out()).contains("FAIL the certificate matches its SHA-256")
                .contains("FAIL the certificate is signed").contains("NOT VALID");

        Path proof = tmp.resolve("proof.json");
        Path old = tmp.resolve("saved.json");
        Files.writeString(proof, JSON.writeValueAsString(notary.consistency(3, 6)));
        Files.writeString(old, JSON.writeValueAsString(saved));
        assertThat(verifier("consistency", proof.toString(), "--saved", old.toString()).code()).isZero();
        Files.writeString(proof, JSON.writeValueAsString(notary.consistency(3, 6)).replace("\"treeSize\":6", "\"treeSize\":7"));
        assertThat(verifier("consistency", proof.toString(), "--saved", old.toString()).out()).contains("FAIL the newer head");
        Files.writeString(proof, JSON.writeValueAsString(notary.consistency(3, 6)));
        Files.writeString(old, JSON.writeValueAsString(saved).replace(saved.rootHash(), "ab".repeat(32)));
        assertThat(verifier("consistency", proof.toString(), "--saved", old.toString()).code()).isEqualTo(1);
    }

    @Test
    void theOpenBaoSignerNeverReturnsASignatureThatDoesNotCheckOut() throws Exception {
        InMemoryNotarySigner key = new InMemoryNotarySigner();            // plays the vault
        boolean[] broken = {false};
        List<String> calls = new ArrayList<>();
        HttpServer bao = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        bao.createContext("/", x -> {
            calls.add(x.getRequestMethod() + " " + x.getRequestURI().getPath() + " " + x.getRequestHeaders().getFirst("X-Vault-Token"));
            String body = new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            NotarySigner.Signed probe = key.sign(new byte[0]);
            Map<String, Object> data = Map.of();
            if (x.getRequestURI().getPath().contains("/sign/")) {
                byte[] input = Base64.getDecoder().decode((String) JSON.readValue(body, Map.class).get("input"));
                data = Map.of("signature", "vault:v2:" + key.sign(broken[0] ? new byte[]{1} : input).signature());
            } else if (x.getRequestMethod().equals("GET")) {
                data = Map.of("type", "ed25519", "latest_version", 2, "keys", Map.of("1", Map.of("public_key", "AAAA"),
                        "2", Map.of("public_key", probe.publicKey())));
            }
            byte[] out = JSON.writeValueAsString(Map.of("data", data)).getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().add("Content-Type", "application/json");
            x.sendResponseHeaders(200, out.length);
            x.getResponseBody().write(out);
            x.close();
        });
        bao.start();
        try {
            OpenBaoNotarySigner s = new OpenBaoNotarySigner("http://127.0.0.1:" + bao.getAddress().getPort(), "tok", "forgetops-notary");
            NotarySigner.Signed signed = s.sign("hello".getBytes(StandardCharsets.UTF_8));
            assertThat(signed.keyId()).isEqualTo(key.currentKeyId()).isEqualTo(s.currentKeyId());
            assertThat(calls).contains("POST /v1/transit/keys/forgetops-notary tok", "POST /v1/transit/sign/forgetops-notary tok");
            broken[0] = true;
            assertThatThrownBy(() -> s.sign("hello".getBytes(StandardCharsets.UTF_8))).hasMessageContaining("nothing was signed");
        } finally {
            bao.stop(0);
        }
    }

    // ---------------------------------------------------------------- helpers

    private UUID issue(int score) {
        UUID id = UUID.randomUUID();
        String body = "{\"certificateId\":\"" + id + "\",\"issuedAt\":\"2026-12-26T00:00:00Z\",\"outcome\":\"COMPLETED\",\"score\":{\"grade\":\"FORGOTTEN\",\"value\":" + score + "}}";
        certificates.insert(new Certificate(id, UUID.randomUUID(), "w", "run-" + id, score, "FORGOTTEN", body,
                Notary.sha256(body), null, null, "2026-12-26T00:00:00Z"));
        return id;
    }

    private void tamper(UUID id, java.util.function.Function<Certificate, String> body, String sha) {
        certificates.saved.replaceAll(c -> c.id().equals(id) ? new Certificate(c.id(), c.subjectId(), c.workflowId(),
                c.runId(), c.score(), c.grade(), body.apply(c), sha == null ? c.bodySha256() : Notary.sha256(body.apply(c)),
                c.signature(), c.keyId(), c.issuedAt()) : c);
    }

    private record Ran(int code, String out) {
    }

    private static Ran verifier(String... args) throws Exception {
        List<String> all = new ArrayList<>(List.of("python3", "scripts/verify_receipt.py"));
        all.addAll(List.of(args));
        return run(all.toArray(String[]::new));
    }

    private static Ran run(String... command) throws Exception {
        try {
            Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            return p.waitFor(60, TimeUnit.SECONDS) ? new Ran(p.exitValue(), out) : new Ran(-1, out);
        } catch (java.io.IOException e) {
            return new Ran(-1, "");
        }
    }
}
