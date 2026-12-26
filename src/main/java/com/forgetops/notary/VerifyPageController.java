package com.forgetops.notary;

import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;

/**
 * Day 15: the public receipt checker. One self-contained HTML file; all the checking happens in the visitor's
 * browser, so it can also be saved, opened offline, or hosted by somebody else.
 *
 * The content policy allows exactly the script and the style that are in the file, by their SHA-256. A receipt
 * is a file from a stranger: even if one managed to smuggle markup into the page, the browser would not run it.
 * connect-src 'self' means the page can talk to this server only, and it does so only for the log comparison.
 */
@RestController
public class VerifyPageController {

    static final String PAGE = "web/verify.html";
    private final byte[] html;
    private final String policy;

    public VerifyPageController() throws IOException {
        this.html = new ClassPathResource(PAGE).getContentAsByteArray();
        String text = new String(html, StandardCharsets.UTF_8);
        this.policy = "default-src 'none'; script-src " + hashOf(text, "script") + "; style-src " + hashOf(text, "style")
                + "; img-src data:; connect-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'; "
                + "require-trusted-types-for 'script'";
    }

    @GetMapping("/verify")
    public ResponseEntity<byte[]> page() {
        return ResponseEntity.ok().contentType(new MediaType("text", "html", StandardCharsets.UTF_8))
                .header("Content-Security-Policy", policy).body(html);
    }

    /** The browser hashes the exact text between the tags, so we do the same. One of each, by design. */
    static String hashOf(String html, String tag) {
        int start = html.indexOf("<" + tag + ">") + tag.length() + 2;
        int end = html.indexOf("</" + tag + ">");
        if (start < tag.length() + 2 || end < start || html.indexOf("<" + tag, start) >= 0) {
            throw new IllegalStateException(PAGE + " must have exactly one <" + tag + "> element");
        }
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(html.substring(start, end).getBytes(StandardCharsets.UTF_8));
            return "'sha256-" + Base64.getEncoder().encodeToString(hash) + "'";
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
