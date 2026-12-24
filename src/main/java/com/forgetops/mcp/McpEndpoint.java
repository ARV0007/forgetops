package com.forgetops.mcp;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.util.Arrays;
import java.util.List;

/**
 * Day 11: POST /mcp, the MCP endpoint (Streamable HTTP). GET and DELETE answer 405: this server opens no
 * server-to-client stream and keeps no session.
 *
 * Security, in this order:
 *  1. Spring Security: a valid API key with the AGENT or OPERATOR role (X-API-Key or Authorization: Bearer).
 *  2. Origin: if a browser sent one, it must be on the allowlist (forgetops.mcp.allowed-origins, empty by
 *     default). This is the spec's defence against DNS rebinding: a web page whose domain resolves to
 *     127.0.0.1 can't reach this endpoint through the visitor's browser.
 *  3. Content-Type must be application/json (415 otherwise; found live: curl's default form type made the
 *     container swallow the body, which looked like a parse error).
 *  4. Size (64 KB), rate limits (model calls inside ask_counsel), read-only tools.
 */
@RestController
public class McpEndpoint {

    private final McpServer server;
    private final List<String> allowedOrigins;

    public McpEndpoint(McpTools tools, @Value("${forgetops.mcp.allowed-origins:}") String allowedOrigins) {
        this.server = new McpServer(tools);
        this.allowedOrigins = Arrays.stream(allowedOrigins.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    /** JSON only: anything else is a 415 before the body is read (a web form's body would be eaten as parameters). */
    @PostMapping(value = "/mcp", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> post(@RequestBody(required = false) String body, HttpServletRequest request,
                                       Principal caller) {
        String origin = request.getHeader("Origin");
        if (origin != null && !allowedOrigins.contains(origin)) {
            McpServer.Reply refused = McpServer.error(403, null, McpServer.INVALID_REQUEST, "Origin not allowed", null);
            return ResponseEntity.status(HttpStatus.FORBIDDEN).contentType(MediaType.APPLICATION_JSON).body(refused.json());
        }
        McpServer.Reply reply = server.handle(body == null ? "" : body, request::getHeader, caller.getName());
        if (reply.json() == null) {
            return ResponseEntity.status(reply.status()).build();
        }
        return ResponseEntity.status(reply.status()).contentType(MediaType.APPLICATION_JSON).body(reply.json());
    }

    @RequestMapping(value = "/mcp", method = {RequestMethod.GET, RequestMethod.DELETE})
    public ResponseEntity<Void> noStreamNoSession() {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).header(HttpHeaders.ALLOW, "POST").build();
    }
}
