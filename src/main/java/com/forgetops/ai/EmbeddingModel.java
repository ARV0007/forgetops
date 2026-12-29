package com.forgetops.ai;

import java.util.List;

/** Turns text into a vector of numbers so "similar meaning" becomes "nearby points". */
public interface EmbeddingModel {

    float[] embed(String text);

    String modelName();

    /** Day 19: many texts in one call. The answers come back in the same order. */
    default List<float[]> embedAll(List<String> texts) {
        return texts.stream().map(this::embed).toList();
    }
}
