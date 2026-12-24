package com.forgetops.mcp;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Day 11: the Model Context Protocol, spoken over one HTTP endpoint (POST /mcp), written from the spec.
 *
 * DUAL-ERA, as the spec allows:
 *  - MODERN (2026-07-28): stateless. No handshake; every request carries its protocol version in
 *    params._meta, mirrored in the MCP-Protocol-Version, Mcp-Method and Mcp-Name headers, which must match
 *    the body (400 HeaderMismatch otherwise). server/discover says what we support. Results carry
 *    resultType, our identity in _meta, and cache hints (ttlMs, cacheScope) on list and read results.
 *  - LEGACY (2025-11-25, 2025-06-18, 2025-03-26): the client starts with initialize, then sends requests
 *    without _meta. We answer initialize but never mint a session id: every request stands on its own anyway.
 *
 * Pure: takes a body and headers, returns a status and a body. McpEndpoint does the HTTP part, McpTools the work.
 * Everything here is read-only: no tool can start, approve or change an erasure.
 */
public class McpServer {

    static final String MODERN = "2026-07-28";
    static final List<String> LEGACY = List.of("2025-11-25", "2025-06-18", "2025-03-26");
    static final List<String> SUPPORTED = List.of(MODERN, "2025-11-25", "2025-06-18", "2025-03-26");

    static final String META_VERSION = "io.modelcontextprotocol/protocolVersion";
    static final String META_SERVER_INFO = "io.modelcontextprotocol/serverInfo";

    static final int PARSE_ERROR = -32700;
    static final int INVALID_REQUEST = -32600;
    static final int METHOD_NOT_FOUND = -32601;
    static final int INVALID_PARAMS = -32602;
    static final int INTERNAL_ERROR = -32603;
    static final int LEGACY_RESOURCE_NOT_FOUND = -32002;
    static final int HEADER_MISMATCH = -32020;
    static final int UNSUPPORTED_VERSION = -32022;

    /** Methods whose target is mirrored into the Mcp-Name header. */
    private static final Set<String> NAMED = Set.of("tools/call", "resources/read", "prompts/get");
    /** List and read results may be cached by the client, but only privately: they depend on who asks. */
    private static final long TTL_MS = 30_000;

    static final Map<String, Object> SERVER_INFO = Map.of("name", "forgetops", "title", "ForgetOps", "version", "0.11.0");
    static final String INSTRUCTIONS = "ForgetOps knows where each person's data lives and erases it provably. "
            + "Start with find_person, then where_is. Every tool is read-only: erasures are requested and approved "
            + "by people through the ForgetOps API, never by an agent. Tool results hold no personal data values.";

    private static final Logger log = LoggerFactory.getLogger(McpServer.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** status 202 or 405 come with no body (json == null). */
    public record Reply(int status, String json) {
    }

    private final McpTools tools;

    public McpServer(McpTools tools) {
        this.tools = tools;
    }

    /** header: case-insensitive header lookup (null when absent). caller: the authenticated API key's name. */
    public Reply handle(String body, Function<String, String> header, String caller) {
        Object parsed;
        try {
            parsed = JSON.readValue(body, Object.class);
        } catch (RuntimeException e) {
            return error(400, null, PARSE_ERROR, "Parse error: the body is not JSON", null);
        }
        if (!(parsed instanceof Map<?, ?> message)) {
            return error(400, null, INVALID_REQUEST, "The body must be one JSON-RPC message (batches are not supported)", null);
        }
        Object id = message.get("id");
        if (!"2.0".equals(message.get("jsonrpc")) || !(message.get("method") instanceof String method)) {
            return error(400, id, INVALID_REQUEST, "Not a JSON-RPC 2.0 request", null);
        }
        if (!message.containsKey("id")) {
            return new Reply(202, null);           // a notification (e.g. notifications/initialized): accepted, no body
        }
        if (id == null || !(id instanceof String || id instanceof Number)) {
            return error(400, null, INVALID_REQUEST, "The id must be a string or a number", null);
        }
        Map<?, ?> params = message.get("params") instanceof Map<?, ?> p ? p : Map.of();
        Map<?, ?> meta = params.get("_meta") instanceof Map<?, ?> m ? m : Map.of();
        Object version = meta.get(META_VERSION);

        if ("initialize".equals(method)) {
            return legacyInitialize(id, params, caller);
        }
        if (version != null) {
            return modern(id, method, params, String.valueOf(version), header, caller);
        }
        return legacy(id, method, params, header, caller);
    }

    // ------------------------------------------------------------------ modern (2026-07-28)

    private Reply modern(Object id, String method, Map<?, ?> params, String version, Function<String, String> header,
                         String caller) {
        if (!MODERN.equals(version)) {
            return error(400, id, UNSUPPORTED_VERSION, "Unsupported protocol version",
                    Map.of("supported", SUPPORTED, "requested", version));
        }
        String mismatch = headerMismatch(method, params, version, header);
        if (mismatch != null) {
            return error(400, id, HEADER_MISMATCH, "Header mismatch: " + mismatch, null);
        }
        log.info("MCP {} {} by {}{}", version, method, caller, nameOf(params).isEmpty() ? "" : " " + nameOf(params));
        Map<String, Object> result;
        switch (method) {
            case "server/discover" -> {
                result = new LinkedHashMap<>();
                result.put("supportedVersions", SUPPORTED);
                result.put("capabilities", capabilities());
                result.put("instructions", INSTRUCTIONS);
                cacheable(result);
            }
            case "tools/list" -> {
                result = new LinkedHashMap<>();
                result.put("tools", tools.definitions());
                cacheable(result);
            }
            case "tools/call" -> {
                Reply bad = checkToolCall(id, params);
                if (bad != null) {
                    return bad;
                }
                result = tools.call(String.valueOf(params.get("name")), arguments(params), caller);
            }
            case "resources/list" -> {
                result = new LinkedHashMap<>();
                result.put("resources", tools.resources());
                cacheable(result);
            }
            case "resources/read" -> {
                Map<String, Object> contents = tools.read(String.valueOf(params.get("uri")));
                if (contents == null) {
                    return error(200, id, INVALID_PARAMS, "Resource not found: " + params.get("uri"), null);
                }
                result = new LinkedHashMap<>();
                result.put("contents", List.of(contents));
                cacheable(result);
            }
            default -> {
                return error(404, id, METHOD_NOT_FOUND, "Method not found: " + method, null);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("resultType", "complete");
        out.putAll(result);
        out.put("_meta", Map.of(META_SERVER_INFO, SERVER_INFO));
        return ok(id, out);
    }

    /**
     * The headers must say what the body says. Otherwise a gateway routing on headers and this server acting on
     * the body could disagree about which tool runs.
     */
    static String headerMismatch(String method, Map<?, ?> params, String version, Function<String, String> header) {
        String headerVersion = header.apply("MCP-Protocol-Version");
        if (headerVersion == null) {
            return "the MCP-Protocol-Version header is missing";
        }
        if (!headerVersion.trim().equals(version)) {
            return "MCP-Protocol-Version header '" + headerVersion.trim() + "' does not match the body's '" + version + "'";
        }
        String headerMethod = header.apply("Mcp-Method");
        if (headerMethod == null) {
            return "the Mcp-Method header is missing";
        }
        if (!headerMethod.trim().equals(method)) {
            return "Mcp-Method header does not match the body's method";
        }
        if (NAMED.contains(method)) {
            String headerName = header.apply("Mcp-Name");
            if (headerName == null) {
                return "the Mcp-Name header is missing";
            }
            String decoded = decode(headerName.trim());
            if (decoded == null || !decoded.equals(nameOf(params))) {
                return "Mcp-Name header does not match the body's " + ("tools/call".equals(method) || "prompts/get".equals(method) ? "name" : "uri");
            }
        }
        return null;
    }

    /** "=?base64?...?=" is Base64 of UTF-8; anything else is the value as is. null = not valid Base64. */
    static String decode(String value) {
        if (value.startsWith("=?base64?") && value.endsWith("?=") && value.length() >= 11) {
            try {
                return new String(Base64.getDecoder().decode(value.substring(9, value.length() - 2)), StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
        return value;
    }

    // ------------------------------------------------------------------ legacy (2025-11-25 and earlier)

    private Reply legacyInitialize(Object id, Map<?, ?> params, String caller) {
        Object requested = params.get("protocolVersion");
        String version = LEGACY.contains(String.valueOf(requested)) ? String.valueOf(requested) : LEGACY.getFirst();
        log.info("MCP initialize by {} (asked {}, answering {})", caller, requested, version);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("protocolVersion", version);
        result.put("capabilities", capabilities());
        result.put("serverInfo", SERVER_INFO);
        result.put("instructions", INSTRUCTIONS);
        return ok(id, result);
    }

    private Reply legacy(Object id, String method, Map<?, ?> params, Function<String, String> header, String caller) {
        String headerVersion = header.apply("MCP-Protocol-Version");
        if (headerVersion != null && MODERN.equals(headerVersion.trim())) {
            return error(400, id, HEADER_MISMATCH,
                    "Header mismatch: MCP-Protocol-Version is " + MODERN + " but the body has no _meta protocol version", null);
        }
        if (headerVersion != null && !LEGACY.contains(headerVersion.trim())) {
            return error(400, id, UNSUPPORTED_VERSION, "Unsupported protocol version",
                    Map.of("supported", SUPPORTED, "requested", headerVersion.trim()));
        }
        log.info("MCP legacy {} by {}{}", method, caller, nameOf(params).isEmpty() ? "" : " " + nameOf(params));
        Map<String, Object> result = new LinkedHashMap<>();
        switch (method) {
            case "ping" -> {
                // an empty result
            }
            case "server/discover" -> {
                result.put("supportedVersions", SUPPORTED);
                result.put("capabilities", capabilities());
                result.put("instructions", INSTRUCTIONS);
            }
            case "tools/list" -> result.put("tools", tools.definitions());
            case "tools/call" -> {
                Reply bad = checkToolCall(id, params);
                if (bad != null) {
                    return bad;
                }
                Map<String, Object> called = tools.call(String.valueOf(params.get("name")), arguments(params), caller);
                result.putAll(called);
            }
            case "resources/list" -> result.put("resources", tools.resources());
            case "resources/read" -> {
                Map<String, Object> contents = tools.read(String.valueOf(params.get("uri")));
                if (contents == null) {
                    return error(200, id, LEGACY_RESOURCE_NOT_FOUND, "Resource not found: " + params.get("uri"), null);
                }
                result.put("contents", List.of(contents));
            }
            default -> {
                return error(200, id, METHOD_NOT_FOUND, "Method not found: " + method, null);
            }
        }
        return ok(id, result);
    }

    // ------------------------------------------------------------------ shared

    private Reply checkToolCall(Object id, Map<?, ?> params) {
        if (!(params.get("name") instanceof String name) || !tools.has(name)) {
            return error(200, id, INVALID_PARAMS, "Unknown tool: " + params.get("name"), null);
        }
        if (params.get("arguments") != null && !(params.get("arguments") instanceof Map<?, ?>)) {
            return error(200, id, INVALID_PARAMS, "arguments must be an object", null);
        }
        return null;
    }

    private static Map<?, ?> arguments(Map<?, ?> params) {
        return params.get("arguments") instanceof Map<?, ?> a ? a : Map.of();
    }

    private static String nameOf(Map<?, ?> params) {
        Object name = params.get("name") != null ? params.get("name") : params.get("uri");
        return name == null ? "" : String.valueOf(name);
    }

    private static Map<String, Object> capabilities() {
        return Map.of("tools", Map.of("listChanged", false), "resources", Map.of("listChanged", false));
    }

    private static void cacheable(Map<String, Object> result) {
        result.put("ttlMs", TTL_MS);
        result.put("cacheScope", "private");
    }

    private static Reply ok(Object id, Map<String, Object> result) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("jsonrpc", "2.0");
        out.put("id", id);
        out.put("result", result);
        return new Reply(200, JSON.writeValueAsString(out));
    }

    static Reply error(int status, Object id, int code, String message, Object data) {
        Map<String, Object> err = new LinkedHashMap<>();
        err.put("code", code);
        err.put("message", message);
        if (data != null) {
            err.put("data", data);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("jsonrpc", "2.0");
        if (id != null) {
            out.put("id", id);
        }
        out.put("error", err);
        return new Reply(status, JSON.writeValueAsString(out));
    }

    /** For tests and the endpoint: the headers of a request as a case-insensitive lookup. */
    static Function<String, String> headers(Map<String, String> values) {
        Map<String, String> lower = new LinkedHashMap<>();
        values.forEach((k, v) -> lower.put(k.toLowerCase(java.util.Locale.ROOT), v));
        return name -> lower.get(name.toLowerCase(java.util.Locale.ROOT));
    }
}
