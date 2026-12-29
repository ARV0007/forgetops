package com.forgetops.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.function.Predicate;

/**
 * Day 19: how ForgetOps talks to the vector store, the key vault and the AI model.
 *
 * Connections stay open and are used again, which saves time. But the other side hangs up after a while (Qdrant
 * after about 5 seconds, Java kept them for 30). Pick up the phone in just that moment, and nobody is there: one
 * customer in 700 got an error in the load test on the Mac. So:
 *  - we hang up first (2 seconds without use)
 *  - if the line still breaks before a single byte of an answer arrives, we call again, but only for requests
 *    where asking twice does no harm. The caller says which ones those are.
 *  - nobody waits for ever: every call has a time limit
 */
public final class Http {

    private static final Logger log = LoggerFactory.getLogger(Http.class);
    private static final String KEEP_ALIVE = "jdk.httpclient.keepalive.timeout";
    private static final int TRIES = 3;

    static {
        hangUpFirst();
    }

    private Http() {
    }

    /** Java reads this setting once, when the first connection is made, so main() calls it before anything else. */
    public static void hangUpFirst() {
        if (System.getProperty(KEEP_ALIVE) == null) {
            System.setProperty(KEEP_ALIVE, "2");
        }
    }

    /** harmlessTwice: may this request be sent again if the connection broke before any answer? */
    public static RestClient.Builder client(String baseUrl, Duration limit, Predicate<HttpRequest> harmlessTwice) {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(5))
                .build());
        factory.setReadTimeout(limit);
        return RestClient.builder().requestFactory(factory).baseUrl(baseUrl).requestInterceptor(callAgain(harmlessTwice));
    }

    private static ClientHttpRequestInterceptor callAgain(Predicate<HttpRequest> harmlessTwice) {
        return (request, body, execution) -> {
            for (int attempt = 1; ; attempt++) {
                try {
                    return execution.execute(request, body);
                } catch (HttpTimeoutException tooSlow) {
                    throw tooSlow;                       // it may still be working on it; asking again makes it worse
                } catch (IOException broken) {
                    if (attempt == TRIES || !harmlessTwice.test(request)) {
                        throw broken;
                    }
                    log.info("{} {}: the connection broke before an answer came; asking again", request.getMethod(),
                            request.getURI().getHost());
                    pause(attempt * 50L);
                }
            }
        };
    }

    private static void pause(long ms) throws IOException {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while waiting to ask again", e);
        }
    }
}
