import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.LongAdder;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Day 19: NOT an AI. It speaks Ollama's protocol and answers at once with canned sentences, so a load test
 * measures ForgetOps instead of the laptop's GPU. Any number measured with it must say so.
 *
 *   java loadtest/StandInModel.java [port] [chat delay ms] [embedding delay ms]
 *
 * Embeddings are real enough for the checks that need them: same words, same vector; other words, another one.
 * GET /stats says how many calls it got.
 */
public class StandInModel {

    private static final int DIM = 768;
    private static final Pattern STRING = Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final Pattern WORD = Pattern.compile("[a-z0-9]{3,}");
    private static final Pattern NAME = Pattern.compile("I am ([A-Z][a-z]+ [A-Z][a-z]+)");
    private static final Pattern PHONE = Pattern.compile("\\+?\\d[\\d ]{8,15}\\d");
    private static final LongAdder CHATS = new LongAdder();
    private static final LongAdder EMBEDDINGS = new LongAdder();

    public static void main(String[] args) throws IOException {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 11500;
        long chatDelay = args.length > 1 ? Long.parseLong(args[1]) : 0;
        long embedDelay = args.length > 2 ? Long.parseLong(args[2]) : 0;
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 1024);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/api/chat", x -> {
            String body = read(x);
            CHATS.increment();
            pause(chatDelay);
            reply(x, "{\"message\":{\"role\":\"assistant\",\"content\":" + quote(answer(body))
                    + "},\"done\":true,\"prompt_eval_count\":" + body.length() / 4 + ",\"eval_count\":12}");
        });
        server.createContext("/api/embed", x -> {
            List<String> texts = inputs(read(x));
            EMBEDDINGS.add(texts.size());
            pause(embedDelay);
            StringBuilder out = new StringBuilder("{\"embeddings\":[");
            for (int i = 0; i < texts.size(); i++) {
                out.append(i == 0 ? "" : ",").append(vector(texts.get(i)));
            }
            reply(x, out.append("]}").toString());
        });
        server.createContext("/stats", x -> {
            read(x);
            reply(x, "{\"chats\":" + CHATS.sum() + ",\"embeddings\":" + EMBEDDINGS.sum() + "}");
        });
        server.createContext("/api/tags", x -> {
            read(x);
            reply(x, "{\"models\":[{\"name\":\"stand-in\"}]}");
        });
        server.start();
        System.out.println("Stand-in model (not an AI) on 127.0.0.1:" + port);
    }

    /** Which question is it? Told apart by the JSON schema the app asks for. */
    private static String answer(String body) {
        if (body.contains("\"facts\"")) {
            List<String> facts = new ArrayList<>();
            String user = lastContent(body);
            Matcher name = NAME.matcher(user);
            if (name.find()) {
                facts.add("Customer name: " + name.group(1));
            }
            Matcher phone = PHONE.matcher(user);
            if (phone.find()) {
                facts.add("Phone: " + phone.group().trim());
            }
            return "{\"facts\":[" + String.join(",", facts.stream().map(StandInModel::quote).toList()) + "]}";
        }
        if (body.contains("\"refersToCustomer\"")) {
            return "{\"refersToCustomer\":false,\"spans\":[],\"reason\":\"someone else\"}";
        }
        if (body.contains("\"format\"") && body.contains("\"message\"") && body.contains("Never make up her details")) {
            return "{\"message\":\"Can you read me the delivery details you have on file?\"}";
        }
        return "Thanks for writing to us. We will look into it right away.";
    }

    /** The text of the last message in the request. */
    private static String lastContent(String body) {
        String last = "";
        int from = 0;
        while (true) {
            int at = body.indexOf("\"content\":", from);
            if (at < 0) {
                return last;
            }
            Matcher m = STRING.matcher(body);
            if (m.find(at + "\"content\":".length())) {
                last = unquote(m.group(1));
                from = m.end();
            } else {
                return last;
            }
        }
    }

    /** "input": "one text" or "input": ["several", "texts"] */
    private static List<String> inputs(String body) {
        List<String> out = new ArrayList<>();
        int at = body.indexOf("\"input\":") + "\"input\":".length();
        boolean several = body.substring(at).stripLeading().startsWith("[");
        Matcher m = STRING.matcher(body);
        int from = at;
        while (m.find(from)) {
            out.add(unquote(m.group(1)));
            from = m.end();
            if (!several || body.substring(from).stripLeading().startsWith("]")) {
                break;
            }
        }
        return out;
    }

    /** Every word nudges one of 768 numbers up or down; the result is scaled to length 1. */
    private static String vector(String text) {
        float[] v = new float[DIM];
        Matcher m = WORD.matcher(text.toLowerCase());
        while (m.find()) {
            int h = m.group().hashCode() * 0x9E3779B1;
            v[(h >>> 8) % DIM] += (h & 1) == 0 ? 1 : -1;
        }
        double n = 0;
        for (float f : v) {
            n += f * f;
        }
        float scale = n == 0 ? 1 : (float) (1 / Math.sqrt(n));
        StringBuilder out = new StringBuilder("[");
        for (int i = 0; i < DIM; i++) {
            out.append(i == 0 ? "" : ",").append(v[i] == 0 ? "0" : Float.toString(v[i] * scale));
        }
        return out.append(']').toString();
    }

    private static String read(HttpExchange x) throws IOException {
        return new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    }

    private static void reply(HttpExchange x, String json) throws IOException {
        byte[] data = json.getBytes(StandardCharsets.UTF_8);
        x.getResponseHeaders().set("Content-Type", "application/json");
        x.sendResponseHeaders(200, data.length);
        x.getResponseBody().write(data);
        x.close();
    }

    private static void pause(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String quote(String s) {
        return '"' + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + '"';
    }

    private static String unquote(String s) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '\\' || i + 1 == s.length()) {
                out.append(c);
                continue;
            }
            char e = s.charAt(++i);
            switch (e) {
                case 'n' -> out.append('\n');
                case 't' -> out.append('\t');
                case 'r' -> out.append('\r');
                case 'u' -> {
                    out.append((char) Integer.parseInt(s.substring(i + 1, i + 5), 16));
                    i += 4;
                }
                default -> out.append(e);
            }
        }
        return out.toString();
    }
}
