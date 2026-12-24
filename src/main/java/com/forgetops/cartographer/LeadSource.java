package com.forgetops.cartographer;

import java.util.List;
import java.util.UUID;

/**
 * Day 12: copies someone else already found her in, for the hunt to adopt. The Adversary is the source:
 * it saw the company's AI being given these copies when it answered (as her, or with her details inside),
 * after her erasure. Kept encrypted under her key (EvidenceLocker), so they disappear with the shred.
 */
public interface LeadSource {

    record Lead(String store, String locator) {
    }

    List<Lead> leads(UUID subjectId);

    LeadSource NONE = subjectId -> List.of();
}
