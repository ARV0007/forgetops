package com.forgetops.common;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.http.HttpMethod;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Day 19: a server that hangs up without a word, as Qdrant did once in 700 requests. */
@Timeout(30)
class HttpTest {

    private ServerSocket server;
    private final AtomicInteger requests = new AtomicInteger();
    private volatile int hangUps;
    private volatile long answerAfterMs;

    @BeforeEach
    void setUp() throws Exception {
        server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        Thread.ofVirtual().start(() -> {
            while (!server.isClosed()) {
                try {
                    Socket s = server.accept();
                    Thread.ofVirtual().start(() -> serve(s));
                } catch (Exception closed) {
                    return;
                }
            }
        });
    }

    @AfterEach
    void tearDown() throws Exception {
        server.close();
    }

    @Test
    void aBrokenConnectionIsTriedAgain() {
        hangUps = 2;

        assertThat(post(client(true))).isEqualTo("ok");

        assertThat(requests).hasValue(3);
    }

    @Test
    void butNotForEver() {
        hangUps = 100;
        RestClient http = client(true);

        assertThatThrownBy(() -> post(http)).isInstanceOf(ResourceAccessException.class);

        assertThat(requests).hasValue(3);
    }

    /** A second snapshot, or a second "delete" that finds nothing: those must be decided by the caller. */
    @Test
    void whatWouldDoHarmTwiceIsSentOnce() {
        hangUps = 1;
        RestClient http = client(false);

        assertThatThrownBy(() -> post(http)).isInstanceOf(ResourceAccessException.class);

        assertThat(requests).hasValue(1);
    }

    @Test
    void nobodyWaitsForEverAndASlowServerIsNotAskedTwice() {
        answerAfterMs = 5_000;
        RestClient http = Http.client(url(), Duration.ofMillis(300), r -> true).build();

        assertThatThrownBy(() -> post(http)).isInstanceOf(ResourceAccessException.class);

        assertThat(requests).hasValue(1);
    }

    @Test
    void weHangUpBeforeTheOtherSideDoes() {
        client(true);
        assertThat(Integer.parseInt(System.getProperty("jdk.httpclient.keepalive.timeout"))).isLessThan(5);
    }

    private String url() {
        return "http://127.0.0.1:" + server.getLocalPort();
    }

    private RestClient client(boolean harmlessTwice) {
        return Http.client(url(), Duration.ofSeconds(5), r -> harmlessTwice && r.getMethod() == HttpMethod.POST).build();
    }

    private static String post(RestClient http) {
        return http.post().uri("/points/query").body("{}").retrieve().body(String.class);
    }

    /** Reads one request, then answers it or closes the connection without a single byte. */
    private void serve(Socket socket) {
        try (socket) {
            InputStream in = socket.getInputStream();
            StringBuilder seen = new StringBuilder();
            while (!seen.toString().endsWith("{}")) {
                int c = in.read();
                if (c < 0) {
                    return;
                }
                seen.append((char) c);
            }
            if (requests.incrementAndGet() <= hangUps) {
                return;
            }
            Thread.sleep(answerAfterMs);
            socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok"
                    .getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {
            // the client gave up
        }
    }
}
