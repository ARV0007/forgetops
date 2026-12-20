package com.forgetops.ai;

/** Turns text into a vector of numbers so "similar meaning" becomes "nearby points". */
public interface EmbeddingModel {

    float[] embed(String text);

    String modelName();
}
