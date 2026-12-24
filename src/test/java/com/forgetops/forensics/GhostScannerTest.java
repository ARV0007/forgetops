package com.forgetops.forensics;

import com.forgetops.forensics.GhostScanner.ScanReport;
import com.forgetops.testsupport.AiFakes.FakeEmbeddingModel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GhostScannerTest {

    private static final String PRIYA_MSG = "Hi, I am Priya. I live at 12 MG Road, Indore.";

    @TempDir
    Path evidence;

    private final FakeEmbeddingModel embedder = new FakeEmbeddingModel();
    private GhostScanner scanner;

    @BeforeEach
    void setUp() {
        scanner = new GhostScanner(evidence, embedder);
    }

    @Test
    void findsTextLeftInAWriteAheadLog() throws Exception {
        Path wal = evidence.resolve("disk-a/collections/support_chunks/0/wal/open-1");
        Files.createDirectories(wal.getParent());
        Files.write(wal, ("\u0000\u0001garbage" + PRIYA_MSG + "\u0002more").getBytes(StandardCharsets.UTF_8));

        ScanReport report = scanner.scan("disk-a", List.of("12 MG Road", "+91 00000"), null);

        assertThat(report.textFindings()).isEqualTo(1);
        assertThat(report.findings().getFirst().file()).endsWith("wal/open-1");
        assertThat(report.findings().getFirst().preview()).contains("12 MG Road");
    }

    @Test
    void findsAVectorHiddenAmongRandomBytes() throws Exception {
        float[] vector = GhostScanner.normalise(embedder.embed(PRIYA_MSG));
        byte[] noise = new byte[4096];
        new Random(7).nextBytes(noise);
        ByteBuffer file = ByteBuffer.allocate(noise.length + vector.length * 4 + 64).order(ByteOrder.LITTLE_ENDIAN);
        file.put(noise);
        for (float f : vector) {
            file.putFloat(f);
        }
        Path mmap = evidence.resolve("disk-b/vector_storage/vectors/chunk_0.mmap");
        Files.createDirectories(mmap.getParent());
        Files.write(mmap, file.array());

        ScanReport report = scanner.scan("disk-b", List.of(), PRIYA_MSG);

        assertThat(report.vectorFindings()).isEqualTo(1);
        assertThat(report.findings().getFirst().offset()).isEqualTo(4096);
    }

    @Test
    void aDifferentMessageDoesNotMatch() throws Exception {
        float[] vector = GhostScanner.normalise(embedder.embed("Rahul from Pune wants his refund"));
        ByteBuffer file = ByteBuffer.allocate(vector.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (float f : vector) {
            file.putFloat(f);
        }
        Path mmap = evidence.resolve("disk-c/chunk_0.mmap");
        Files.createDirectories(mmap.getParent());
        Files.write(mmap, file.array());

        assertThat(scanner.scan("disk-c", List.of("MG Road"), PRIYA_MSG).findings()).isEmpty();
    }

    @Test
    void refusesToReadOutsideTheEvidenceFolder() {
        assertThatThrownBy(() -> scanner.scan("../etc", List.of("x"), null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> scanner.scan("missing", List.of("x"), null)).isInstanceOf(IllegalArgumentException.class);
    }

    /** Day S: a symlink planted inside the evidence folder is not followed, and errors carry no server path. */
    @Test
    void aSymlinkInTheEvidenceFolderIsNotFollowed(@TempDir Path elsewhere) throws Exception {
        Path secret = elsewhere.resolve("secret.txt");
        Files.writeString(secret, "root password: hunter2");
        Files.createDirectories(evidence.resolve("disk-d"));
        Files.createSymbolicLink(evidence.resolve("disk-d/innocent.log"), secret);

        ScanReport report = scanner.scan("disk-d", List.of("hunter2"), null);

        assertThat(report.filesScanned()).isZero();
        assertThat(report.textFindings()).isZero();
        assertThatThrownBy(() -> scanner.scan("missing", List.of("x"), null))
                .hasMessageNotContaining(evidence.toString());
    }

    @Test
    void indexOfFindsBytes() {
        byte[] hay = "abcMG Roadxyz".getBytes(StandardCharsets.UTF_8);
        assertThat(GhostScanner.indexOf(hay, "MG Road".getBytes(StandardCharsets.UTF_8))).isEqualTo(3);
        assertThat(GhostScanner.indexOf(hay, "nope".getBytes(StandardCharsets.UTF_8))).isEqualTo(-1);
    }
}
