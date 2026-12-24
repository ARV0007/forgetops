package com.forgetops.security;

import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;

/**
 * RFC 9457 problem responses written by the security filters (which run before Spring MVC's error
 * handling). Every text here is a fixed sentence: nothing from the request is echoed back.
 */
final class Problems {

    private Problems() {
    }

    static void write(HttpServletResponse response, int status, String title, String detail) throws IOException {
        if (response.isCommitted()) {
            return;
        }
        response.resetBuffer();
        response.setStatus(status);
        response.setContentType("application/problem+json");
        response.setCharacterEncoding("UTF-8");
        response.setHeader("Cache-Control", "no-store");
        response.getWriter().write("{\"status\":" + status + ",\"title\":\"" + title + "\",\"detail\":\"" + detail + "\"}");
        response.flushBuffer();
    }
}
