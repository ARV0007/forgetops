package com.forgetops.lineage;

import com.forgetops.lineage.LineageModel.Passport;
import com.forgetops.lineage.LineageModel.PassportStatus;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Request and response shapes for the lineage API. */
public final class LineageViews {

    private LineageViews() {
    }

    /** "Priya's data now also lives here" (an original copy, e.g. her chat message). */
    public record RegisterCopyRequest(@NotNull UUID subjectId, @NotBlank @Size(max = 100) String store,
                                      @NotBlank @Size(max = 500) String locator,
                                      @NotBlank @Size(max = 40) String purpose) {
    }

    /** "This new thing was made from these copies" (a chunk, a summary, a cached answer...). */
    public record DeriveRequest(@NotBlank @Size(max = 100) String store, @NotBlank @Size(max = 500) String locator,
                                @NotBlank @Size(max = 40) String purpose,
                                @NotEmpty @Size(max = 200) List<UUID> sourcePassportIds) {
    }

    /** The answer to "where does Priya live?". */
    public record SubjectLineage(
            UUID subjectId,
            String externalRef,
            String subjectStatus,
            int totalCopies,
            Map<PassportStatus, Long> copiesByStatus,
            Map<String, List<Passport>> copiesByStore,
            String mermaid) {
    }

    /** "Whose data is inside this one copy?" (used for breach response and shared summaries). */
    public record CopyOccupants(String store, String locator, List<Occupant> subjects) {
    }

    public record Occupant(UUID subjectId, String externalRef, UUID passportId, PassportStatus status) {
    }

    /** Something made (directly or indirectly) from a given copy. */
    public record Descendant(int depth, Passport passport) {
    }
}
