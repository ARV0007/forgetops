package com.forgetops.erasure;

import com.forgetops.erasure.VectorErasureService.Mode;
import com.forgetops.erasure.VectorErasureService.VectorErasureResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/subjects/{id}/erase")
public class ErasureController {

    private final VectorErasureService vectors;

    public ErasureController(VectorErasureService vectors) {
        this.vectors = vectors;
    }

    /** store defaults to qdrant.support_chunks. */
    public record VectorEraseRequest(@Size(max = 100) String store, @NotNull Mode mode) {
    }

    @PostMapping("/vectors")
    public VectorErasureResult eraseVectors(@PathVariable("id") UUID subjectId,
                                            @Valid @RequestBody VectorEraseRequest request) {
        String store = request.store() == null || request.store().isBlank() ? "qdrant.support_chunks" : request.store();
        return vectors.erase(subjectId, store, request.mode());
    }
}
