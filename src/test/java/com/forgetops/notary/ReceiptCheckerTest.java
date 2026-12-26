package com.forgetops.notary;

import com.forgetops.notary.NotaryModel.PublicLog;
import com.forgetops.notary.NotaryModel.Receipt;
import com.forgetops.score.ScoreModel.Certificate;
import com.forgetops.testsupport.Fakes.FakeCertificateRepository;
import com.forgetops.testsupport.Fakes.FakeNotaryRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Day 15: the public log endpoint's answer, the page's content policy, and the page's own JavaScript (run by
 * Node or, on a Mac, osascript) against receipts from the real Notary.
 */
class ReceiptCheckerTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final InMemoryNotarySigner signer = new InMemoryNotarySigner();
    private final FakeNotaryRepository repo = new FakeNotaryRepository();
    private final FakeCertificateRepository certificates = new FakeCertificateRepository();
    private final Notary notary = new Notary(signer, repo, certificates);
    @TempDir
    Path tmp;

    @Test
    void thePublicLogProvesGrowthAndAnswersEvenWhenItCannot() {
        PublicLog empty = notary.publicLog(3);
        assertThat(empty.head()).isNull();
        assertThat(empty.proof()).isNull();
        issue(5);
        assertThat(notary.publicLog(5).proof()).isEmpty();                 // same size: nothing to prove
        assertThat(notary.publicLog(3).proof()).isNotEmpty();
        assertThat(notary.publicLog(6).proof()).isNull();                  // their log was bigger than ours is
        assertThatThrownBy(() -> notary.publicLog(0)).isInstanceOf(IllegalArgumentException.class);
        // hashes, keys and signatures only: no certificate, no ids
        String json = JSON.writeValueAsString(notary.publicLog(3));
        certificates.saved.forEach(c -> assertThat(json).doesNotContain(c.id().toString(), c.subjectId().toString()));
    }

    @Test
    void thePagesPolicyAllowsExactlyItsOwnScriptAndStyle() throws Exception {
        var response = new VerifyPageController().page();
        String policy = response.getHeaders().getFirst("Content-Security-Policy");
        String html = new String(response.getBody(), StandardCharsets.UTF_8);
        assertThat(policy).startsWith("default-src 'none'; script-src 'sha256-").doesNotContain("unsafe", "http", "*")
                .contains(VerifyPageController.hashOf(html, "script"), VerifyPageController.hashOf(html, "style"));
        assertThat(VerifyPageController.hashOf(html.replace("\"use strict\"", "\"use strikt\""), "script"))
                .isNotEqualTo(VerifyPageController.hashOf(html, "script"));
        assertThatThrownBy(() -> VerifyPageController.hashOf(html + "<script>alert(1)</script>", "script"))
                .isInstanceOf(IllegalStateException.class);
        // self-contained, and nothing from a receipt is ever treated as HTML
        assertThat(html).doesNotContain("innerHTML", "insertAdjacentHTML", "document.write", "eval(", "src=\"", "@import", "url(\"");
    }

    @Test
    void thePagesScriptAcceptsEveryGenuineReceiptAndItsLogAsItGrows() throws Exception {
        assumeJavaScript();
        issue(3);
        Receipt early = notary.receipt(certificates.saved.get(1).id());    // size 3
        issue(4);
        for (Receipt r : List.of(early, notary.receipt(certificates.saved.get(0).id()), notary.receipt(certificates.saved.get(6).id()))) {
            JsonNode out = check(JSON.writeValueAsString(r), r.key().keyId(), notary.publicLog(r.head().treeSize()));
            assertThat(out.at("/receipt/ok").asBoolean()).as("%s", out).isTrue();
            assertThat(out.at("/receipt/signer").asString()).isEqualTo("confirmed");
            assertThat(out.at("/log/ok").asBoolean()).as("%s", out).isTrue();
        }
    }

    @Test
    void thePagesScriptRejectsForgeriesAndRepeatsNothingTheyClaim() throws Exception {
        assumeJavaScript();
        issue(6);
        Receipt r = notary.receipt(certificates.saved.get(4).id());
        String good = JSON.writeValueAsString(r);
        List<String> forged = List.of(
                good.replace("\\\"value\\\":94", "\\\"value\\\":99"),
                good.replace("\"leafIndex\":4", "\"leafIndex\":3"),
                good.replace("\"treeSize\":6", "\"treeSize\":7"),
                good.replace(r.inclusionProof().getFirst(), "ab".repeat(32)),
                good.replace(r.head().rootHash(), "cd".repeat(32)),
                good.replace(r.signature(), r.head().signature()));
        for (String text : forged) {
            assertThat(text).isNotEqualTo(good);
            JsonNode out = check(text, "", null);
            assertThat(out.at("/receipt/ok").asBoolean()).as("%s", text).isFalse();
            assertThat(out.at("/receipt").has("certificate")).isFalse();
        }
        for (String junk : List.of("", "{}", "[1,2]", "null", "hello", good.substring(0, 900), good.replace("\"head\"", "\"hat\""))) {
            assertThat(check(junk, "", null).at("/receipt/readable").asBoolean()).as("%s", junk).isFalse();
        }
        assertThat(check(good, "ed25519:" + "0".repeat(32), null).at("/receipt/signer").asString()).isEqualTo("other");
    }

    @Test
    void comparingWithTheLogExposesAForgersKeyAndARewrittenLog() throws Exception {
        assumeJavaScript();
        issue(3);
        String mine = JSON.writeValueAsString(notary.receipt(certificates.saved.get(0).id()));

        // Someone else's notary: a perfect receipt, but not with this company's key.
        FakeCertificateRepository theirs = new FakeCertificateRepository();
        Notary forger = new Notary(new InMemoryNotarySigner(), new FakeNotaryRepository(), theirs);
        issue(theirs, forger, 3);
        JsonNode out = check(JSON.writeValueAsString(forger.receipt(theirs.saved.get(0).id())), "", notary.publicLog(3));
        assertThat(out.at("/receipt/ok").asBoolean()).isTrue();            // offline, nothing is wrong with it
        assertThat(failed(out)).contains("known");

        // The company rebuilds its log without the first certificate, with the real key, and lets it grow.
        certificates.saved.clear();
        repo.entries.clear();
        repo.heads.clear();
        assertThat(failed(check(mine, "", notary.publicLog(3)))).containsExactly("today", "kept");     // empty log
        issue(2);
        assertThat(failed(check(mine, "", notary.publicLog(3)))).containsExactly("kept");              // smaller
        issue(1);
        assertThat(failed(check(mine, "", notary.publicLog(3)))).containsExactly("kept");              // same size
        issue(4);
        assertThat(notary.audit().ok()).isTrue();                          // its own audit sees nothing
        assertThat(failed(check(mine, "", notary.publicLog(3)))).containsExactly("kept");              // bigger
    }

    // ---------------------------------------------------------------- helpers

    private void issue(int count) {
        issue(certificates, notary, count);
    }

    private static void issue(FakeCertificateRepository into, Notary by, int count) {
        for (int i = 0; i < count; i++) {
            UUID id = UUID.randomUUID();
            String body = "{\"certificateId\":\"" + id + "\",\"note\":\"नमस्ते\",\"score\":{\"grade\":\"FORGOTTEN\",\"value\":" + (90 + i) + "}}";
            into.insert(new Certificate(id, UUID.randomUUID(), "w", "run-" + id, 90 + i, "FORGOTTEN", body,
                    Notary.sha256(body), null, null, "2026-12-26T00:00:00Z"));
            by.notarize(id);
        }
    }

    private static List<String> failed(JsonNode out) {
        List<String> ids = new ArrayList<>();
        out.at("/log/checks").forEach(c -> {
            if (!c.get("ok").asBoolean()) {
                ids.add(c.get("id").asString());
            }
        });
        return ids;
    }

    private JsonNode check(String receipt, String key, PublicLog log) throws Exception {
        Path file = Files.writeString(tmp.resolve("receipt.json"), receipt);
        List<String> command = new ArrayList<>(List.of("python3", "scripts/check_in_js.py", "receipt", file.toString(), "--key", key));
        if (log != null) {
            command.addAll(List.of("--log", Files.writeString(tmp.resolve("log.json"), JSON.writeValueAsString(log)).toString()));
        }
        Path out = tmp.resolve("out.txt");
        Process p = new ProcessBuilder(command).redirectOutput(out.toFile()).redirectError(ProcessBuilder.Redirect.INHERIT).start();
        assertThat(p.waitFor(60, TimeUnit.SECONDS)).isTrue();
        return JSON.readTree(Files.readString(out));
    }

    private static void assumeJavaScript() throws Exception {
        boolean found = false;
        try {
            Process p = new ProcessBuilder("python3", "scripts/check_in_js.py", "selftest").inheritIO().start();
            found = p.waitFor(60, TimeUnit.SECONDS);
            if (found && p.exitValue() == 0) {
                return;
            }
        } catch (java.io.IOException e) {
            // no python3: skip below
        }
        assumeTrue(System.getProperty("os.name").startsWith("Mac") || found && has("node"), "python3 and node (or a Mac) are needed");
        throw new AssertionError("The page's script failed its hashing self-test");
    }

    private static boolean has(String program) {
        for (String dir : String.valueOf(System.getenv("PATH")).split(java.io.File.pathSeparator)) {
            if (Files.isExecutable(Path.of(dir, program))) {
                return true;
            }
        }
        return false;
    }
}
