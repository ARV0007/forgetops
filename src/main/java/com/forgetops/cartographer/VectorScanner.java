package com.forgetops.cartographer;

import com.forgetops.company.CompanyModel;
import com.forgetops.surgeon.CopyScanner;
import com.forgetops.vector.VectorStore;
import com.forgetops.vector.VectorStore.Hit;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/** Lets the Cartographer read every chunk in the vector database (the text in its payload). */
@Component
public class VectorScanner implements CopyScanner {

    private static final int MAX_POINTS = 10_000;

    private final VectorStore vectors;

    public VectorScanner(VectorStore vectors) {
        this.vectors = vectors;
    }

    @Override
    public String store() {
        return CompanyModel.STORE_CHUNKS;
    }

    @Override
    public Map<String, String> scanAll() {
        // No collection yet = nothing to scan. Any other failure propagates: a scan that silently
        // skipped Qdrant would report "no untracked copies" when it simply didn't look.
        Map<String, String> out = new LinkedHashMap<>();
        for (Hit hit : vectors.scroll(CompanyModel.COLLECTION, MAX_POINTS)) {
            out.put("point:" + hit.id(), String.valueOf(hit.payload().getOrDefault("text", "")));
        }
        return out;
    }
}
