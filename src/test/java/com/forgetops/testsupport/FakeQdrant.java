package com.forgetops.testsupport;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;

/** The part of Qdrant's REST API a rebuild uses, so a test can make it fail at an exact moment. */
public class FakeQdrant implements AutoCloseable {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final HttpServer server;
    /** physical collection -> point id -> point */
    public final Map<String, TreeMap<String, Map<String, Object>>> collections = new LinkedHashMap<>();
    public final Map<String, String> aliases = new LinkedHashMap<>();
    /** Called with "METHOD path" before each request is served; may throw to break it. */
    public Consumer<String> before = r -> { };

    public FakeQdrant() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @Override
    public void close() {
        server.stop(0);
    }

    @SuppressWarnings("unchecked")
    private synchronized void handle(HttpExchange x) throws IOException {
        byte[] raw = x.getRequestBody().readAllBytes();
        String route = x.getRequestMethod() + " " + x.getRequestURI().getPath();
        int status = 200;
        Object result = true;
        try {
            before.accept(route);
            Map<String, Object> body = raw.length == 0 ? Map.of() : JSON.readValue(raw, Map.class);
            String[] p = x.getRequestURI().getPath().split("/");
            String name = p.length > 2 ? aliases.getOrDefault(p[2], p[2]) : null;
            String rest = p.length > 3 ? String.join("/", List.of(p).subList(3, p.length)) : "";
            if (route.equals("GET /aliases")) {
                result = Map.of("aliases", aliases.entrySet().stream()
                        .map(e -> Map.of("alias_name", e.getKey(), "collection_name", e.getValue())).toList());
            } else if (route.equals("GET /collections")) {
                result = Map.of("collections", collections.keySet().stream().map(c -> Map.of("name", c)).toList());
            } else if (route.equals("POST /collections/aliases")) {
                for (Map<String, Map<String, String>> a : (List<Map<String, Map<String, String>>>) body.get("actions")) {
                    if (a.containsKey("delete_alias")) {
                        aliases.remove(a.get("delete_alias").get("alias_name"));
                    } else {
                        aliases.put(a.get("create_alias").get("alias_name"), a.get("create_alias").get("collection_name"));
                    }
                }
            } else if (x.getRequestMethod().equals("PUT") && rest.isEmpty()) {
                status = collections.containsKey(name) ? 409 : 200;
                collections.putIfAbsent(name, new TreeMap<>());
            } else if (!collections.containsKey(name)) {
                status = 404;
            } else {
                TreeMap<String, Map<String, Object>> points = collections.get(name);
                switch (x.getRequestMethod() + " " + rest) {
                    case "GET " -> result = Map.of("config", Map.of("params", Map.of("vectors", Map.of("size", 2, "distance", "Cosine"))));
                    case "DELETE " -> collections.remove(name);
                    case "PUT points" -> ((List<Map<String, Object>>) body.get("points")).forEach(q -> points.put(q.get("id").toString(), q));
                    case "POST points" -> result = ((List<Object>) body.get("ids")).stream().map(Object::toString)
                            .filter(points::containsKey).map(points::get).toList();
                    case "POST points/count" -> result = Map.of("count", points.size());
                    case "POST points/delete" -> ((List<Object>) body.get("points")).forEach(id -> points.remove(id.toString()));
                    case "POST points/scroll" -> {
                        int limit = ((Number) body.get("limit")).intValue();
                        List<Map<String, Object>> page = new ArrayList<>(body.get("offset") == null ? points.values()
                                : points.tailMap(body.get("offset").toString(), true).values());
                        Map<String, Object> r = new LinkedHashMap<>();
                        r.put("points", page.stream().limit(limit).toList());
                        r.put("next_page_offset", page.size() > limit ? page.get(limit).get("id") : null);
                        result = r;
                    }
                    case "GET snapshots" -> result = List.of();
                    default -> status = 501;
                }
            }
        } catch (RuntimeException broken) {
            status = 500;
        }
        byte[] out = JSON.writeValueAsBytes(Map.of("result", result, "status", status == 200 ? "ok" : "error"));
        x.getResponseHeaders().set("Content-Type", "application/json");
        x.sendResponseHeaders(status, out.length);
        x.getResponseBody().write(out);
        x.close();
    }
}
