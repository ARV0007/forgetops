package com.forgetops.ai;

import com.forgetops.ai.ChatModel.Message;
import com.forgetops.surgeon.Redaction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TraceLogTest {

    @TempDir
    Path tmp;

    @Test
    void redactingOneLineLeavesEveryOtherLineByteForByteTheSame() throws Exception {
        TraceLog log = new TraceLog(tmp.resolve("traces.jsonl"));
        log.write("support-answer", "m", List.of(Message.user("Rahul from Pune")), "ok");
        String shared = log.write("support-answer", "m",
                List.of(Message.system("Context:\n- I am Priya, +91 98765 43210"), Message.user("Anjali here")), "ok");
        log.write("support-answer", "m", List.of(Message.user("Anjali again")), "ok");
        List<String> before = Files.readAllLines(log.file());

        int changed = log.redact(List.of(shared), text -> Redaction.redact(text, List.of("+91 98765 43210", "Priya")));

        List<String> after = Files.readAllLines(log.file());
        assertThat(changed).isEqualTo(1);
        assertThat(after).hasSize(3);
        assertThat(after.get(0)).isEqualTo(before.get(0));
        assertThat(after.get(2)).isEqualTo(before.get(2));
        assertThat(after.get(1)).doesNotContain("Priya", "98765").contains("[forgotten]", "Anjali here");
    }

    @Test
    void deletingRemovesOnlyThoseLines() throws Exception {
        TraceLog log = new TraceLog(tmp.resolve("traces.jsonl"));
        String hers = log.write("memory-extraction", "m", List.of(Message.user("I am Priya")), "{\"facts\":[]}");
        log.write("memory-extraction", "m", List.of(Message.user("I am Rahul")), "{\"facts\":[]}");

        assertThat(log.delete(List.of(hers))).isEqualTo(1);
        assertThat(log.delete(List.of(hers))).isZero();   // second time: nothing to do

        assertThat(log.countLines()).isEqualTo(1);
        assertThat(Files.readString(log.file())).contains("I am Rahul").doesNotContain("Priya");
    }

    /** Day 19: lines are kept parsed in memory. The file still decides: a change behind our back is noticed. */
    @Test
    void aChangeMadeByAnotherProgramIsNoticedAndNothingDeletedStaysInMemory() throws Exception {
        TraceLog log = new TraceLog(tmp.resolve("traces.jsonl"));
        String hers = log.write("support-answer", "m", "cust-priya", List.of(Message.user("I am Priya")), "ok");
        String his = log.write("support-answer", "m", "cust-rahul", List.of(Message.user("I am Rahul")), "ok");
        assertThat(log.allTexts()).containsOnlyKeys(hers, his);

        log.delete(List.of(hers));
        assertThat(log.allTexts()).containsOnlyKeys(his);
        assertThat(log.customers(List.of(hers, his))).containsOnly(java.util.Map.entry(his, "cust-rahul"));

        Files.writeString(log.file(), "{\"traceId\":\"by-hand\",\"customer\":\"cust-zara\",\"response\":\"Zara\"}\n",
                java.nio.file.StandardOpenOption.APPEND);
        assertThat(log.allTexts()).containsOnlyKeys(his, "by-hand");
        assertThat(log.write("support-answer", "m", List.of(Message.user("more")), "ok")).isNotNull();
        assertThat(log.allTexts()).hasSize(3);
        assertThat(new TraceLog(log.file()).allTexts()).isEqualTo(log.allTexts());      // memory and file agree
        Files.delete(log.file());
        assertThat(log.allTexts()).isEmpty();
    }

    /** Day S: prompt logs hold personal data: owner-only, also after a rewrite (redaction). */
    @Test
    void theLogFileIsReadableByItsOwnerOnly() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(tmp.getFileSystem().supportedFileAttributeViews().contains("posix"));
        TraceLog log = new TraceLog(tmp.resolve("private/traces.jsonl"));
        String id = log.write("support-answer", "m", "cust-priya", List.of(Message.user("Call me on +91 98765 43210")), "ok");
        assertThat(java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(log.file())))
                .isEqualTo("rw-------");
        log.redact(List.of(id), text -> text.replace("98765 43210", "[forgotten]"));
        assertThat(java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(log.file())))
                .isEqualTo("rw-------");
    }

    @Test
    void textsReturnsTheReadableContentOfALine() {
        TraceLog log = new TraceLog(tmp.resolve("traces.jsonl"));
        String id = log.write("support-answer", "m", List.of(Message.user("Where is order 4521?")), "On its way");

        assertThat(log.texts(List.of(id)).get(id)).contains("Where is order 4521?", "On its way");
        assertThat(log.texts(List.of("no-such-id"))).isEmpty();
    }
}
