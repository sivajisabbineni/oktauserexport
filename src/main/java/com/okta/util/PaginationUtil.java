package com.okta.util;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

public class PaginationUtil {
    /**
     * Parse an HTTP Link header (possibly provided as a list of header values) and return the value of the "after"
     * query parameter from the rel="next" link if present.
     * Example Link header value:
     * <https://dev-123.okta.com/api/v1/users?after=00ub0oNGTSWTBKOLGLNR&limit=200>; rel="next"
     */
    public static Optional<String> extractAfterFromLink(List<String> linkHeader) {
        if (linkHeader == null || linkHeader.isEmpty()) return Optional.empty();

        for (String headerValue : linkHeader) {
            if (headerValue == null || headerValue.isEmpty()) continue;

            // A single header value can contain multiple comma-separated links
            String[] parts = headerValue.split(",");
            for (String part : parts) {
                String p = part.trim();
                // look for rel="next" (case-insensitive)
                if (!p.toLowerCase().contains("rel=\"next\"")) {
                    continue;
                }

                int start = p.indexOf('<');
                int end = p.indexOf('>');
                if (start >= 0 && end > start) {
                    String url = p.substring(start + 1, end);
                    try {
                        URI uri = URI.create(url);
                        String query = uri.getQuery();
                        if (query == null) continue;
                        String[] pairs = query.split("&");
                        for (String pair : pairs) {
                            int idx = pair.indexOf('=');
                            if (idx > 0) {
                                String key = URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8);
                                String value = URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8);
                                if ("after".equals(key)) {
                                    return Optional.of(value);
                                }
                            }
                        }
                    } catch (Exception ex) {
                        // ignore parse errors and continue to other parts
                    }
                }
            }
        }

        return Optional.empty();
    }

    /**
     * Get text value from a JsonNode using a path-like syntax.
     * Example: getNodeText(user, "profile/firstName") will get the "firstName" field from the "profile" object
     */
    public static String getNodeText(JsonNode node, String path) {
        if (node == null || path == null) return "";
        
        String[] parts = path.split("/");
        JsonNode current = node;
        
        for (String part : parts) {
            current = current.get(part);
            if (current == null || current.isMissingNode()) {
                return "";
            }
        }
        
        return current.asText("");
    }
}