package com.forgetops.company;

import com.forgetops.company.CompanyModel.MarketingContact;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import static com.forgetops.company.CompanyModel.STORE_MARKETING;

/**
 * Campaigns. Purpose "marketing", based on consent, so it stops the moment she withdraws it.
 *
 * The suppression list is the twist: to never market to her again, the shop must remember that
 * she said no. It keeps only HMAC(pepper, channel + contact): a keyed fingerprint. A plain SHA-256
 * of a phone number could be reversed by trying all ten-digit numbers; without the pepper, an HMAC
 * can't. Enrolling someone checks the list first, so a re-imported contact list can't bring her back.
 */
@Service
public class MarketingService {

    static final String PURPOSE = "marketing";
    static final Set<String> CHANNELS = Set.of("whatsapp", "email", "sms");

    /** Thrown when someone tries to enrol a contact that opted out. */
    public static class Suppressed extends RuntimeException {
        public Suppressed() {
            super("This contact opted out of marketing and is on the suppression list");
        }
    }

    private final CompanyRepository repo;
    private final ForgetOpsClient forgetOps;
    private final byte[] pepper;

    public MarketingService(CompanyRepository repo, ForgetOpsClient forgetOps,
                            @Value("${forgetops.company.suppression-pepper}") String pepper) {
        if (pepper == null || pepper.length() < 16) {
            throw new IllegalStateException("forgetops.company.suppression-pepper must be at least 16 characters");
        }
        this.repo = repo;
        this.forgetOps = forgetOps;
        this.pepper = pepper.getBytes(StandardCharsets.UTF_8);
    }

    public MarketingContact enrol(String customerRef, String channel, String contact, String segment) {
        String ch = channel == null ? "" : channel.toLowerCase(Locale.ROOT);
        if (!CHANNELS.contains(ch)) {
            throw new IllegalArgumentException("Channel must be one of " + CHANNELS);
        }
        if (customerRef == null || customerRef.isBlank() || contact == null || contact.isBlank()
                || segment == null || segment.isBlank()) {
            throw new IllegalArgumentException("A marketing contact needs a customer, a contact and a segment");
        }
        if (repo.isSuppressed(fingerprint(ch, contact))) {
            throw new Suppressed();
        }
        UUID id = UUID.randomUUID();
        UUID subject = forgetOps.ensureSubject(customerRef);
        UUID passport = forgetOps.registerOriginal(subject, STORE_MARKETING, "contact:" + id, PURPOSE);
        MarketingContact c = new MarketingContact(id, customerRef, ch, contact.trim(), segment, List.of(passport), null);
        repo.insertMarketingContact(c);
        return c;
    }

    /** Who a campaign would reach today (never anyone on the suppression list). */
    public List<MarketingContact> recipients(String segment) {
        return repo.contactsInSegment(segment).stream()
                .filter(c -> !repo.isSuppressed(fingerprint(c.channel(), c.contact())))
                .toList();
    }

    public boolean isSuppressed(MarketingContact c) {
        return repo.isSuppressed(fingerprint(c.channel(), c.contact()));
    }

    /** Called before a contact is deleted for good: remember the "no", forget the person. */
    public void suppress(MarketingContact c) {
        repo.addSuppression(fingerprint(c.channel(), c.contact()), c.channel());
    }

    /** HMAC-SHA256 of "channel:normalised contact", keyed with the pepper. */
    String fingerprint(String channel, String contact) {
        String normalised = contact.toLowerCase(Locale.ROOT).replaceAll("[\\s()\\-]", "");
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(pepper, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal((channel + ":" + normalised).getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
