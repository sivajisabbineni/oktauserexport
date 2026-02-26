package com.okta;

import com.okta.util.PaginationUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.io.BufferedWriter;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;

public class Main {
    private static final Logger logger = LoggerFactory.getLogger(Main.class);
    public static void main(String[] args) throws IOException {
        logger.info("Starting user export...");

        // Use environment variables or replace these with secure config
        
        
        String oktaDomain = System.getenv().getOrDefault("OKTA_DOMAIN", "https://tenant.okta.com");
        String apiToken = System.getenv().getOrDefault("OKTA_API_TOKEN", "--REDACTED--");
        String groupId = System.getenv().getOrDefault("OKTA_GROUP_ID", "<groupId>");
        if (oktaDomain.isEmpty() || apiToken.isEmpty() || groupId.isEmpty()) {
            logger.error("OKTA_DOMAIN, OKTA_API_TOKEN, and OKTA_GROUP_ID environment variables are required");
            System.exit(1);
        }

        final int pageLimit = 200;
        String afterCursor = null;

        // CSV file rotation settings
        final int usersPerFile = 50000; // write 50000 users per CSV
        int fileIndex = 1;
        int fileUserCount = 0;
        BufferedWriter writer = null;

        // Retry/backoff configuration
        final int maxRetries = 8;
        final long baseWaitSeconds = 1;
        final long maxWaitSeconds = 120;

        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(30))
                .build();
        ObjectMapper mapper = new ObjectMapper();

       try {
            // Open first CSV writer
            writer = openWriter(fileIndex);
            // header: id,status,profile_json
//            writeCsvLine(writer, "id", "status", "profile_json");

            writeCsvLine(writer, "id","status","firstName","lastName","login","lastUpdated");
            //"id","status","firstName","lastName","login","lastUpdated"
//            "id", "login", "firstName", "lastName", "email", "status"

            logger.info("Starting export of users from group: {}", groupId);
            int total = 0;
            while (true) {
                int attempt = 0;
                HttpResponse<String> response = null;

                // Try fetching this page with retry-on-rate-limit
                while (true) {
                    try {
                        String uri = oktaDomain;
                        if (!uri.endsWith("/")) uri += "/";
                        uri += "api/v1/groups/" + groupId + "/users?limit=" + pageLimit;
                        if (afterCursor != null && !afterCursor.isEmpty()) {
                            uri += "&after=" + URLEncoder.encode(afterCursor, StandardCharsets.UTF_8);
                        }

                        logger.info("Fetching users from group {}: {} (attempt {})", groupId, uri, attempt + 1);

                        HttpRequest req = HttpRequest.newBuilder()
                                .uri(URI.create(uri))
                                .timeout(Duration.ofSeconds(60))
                                .header("Authorization", "SSWS " + apiToken)
                                .header("Accept", "application/json")
                                .GET()
                                .build();

                        response = httpClient.send(req, HttpResponse.BodyHandlers.ofString());

                        int status = response.statusCode();

                        if (status == 200) {
                            //iterate over response
                            break; // success
                        }

                        if (status == 429) {
                            // Rate limited. Use Retry-After header if present
                            Optional<String> ra = response.headers().firstValue("Retry-After");
                            long waitSeconds;
                            if (ra.isPresent()) {
                                try {
                                    waitSeconds = Long.parseLong(ra.get());
                                } catch (NumberFormatException nfe) {
                                    waitSeconds = Math.min(maxWaitSeconds, baseWaitSeconds * (1L << attempt));
                                }
                            } else {
                                waitSeconds = baseWaitSeconds * (1L << Math.min(attempt, 30));
                                if (waitSeconds > maxWaitSeconds) waitSeconds = maxWaitSeconds;
                                long jitter = ThreadLocalRandom.current().nextLong(0, Math.max(1, waitSeconds / 2));
                                waitSeconds = Math.min(maxWaitSeconds, waitSeconds + jitter);
                            }

                            attempt++;
                            if (attempt > maxRetries) {
                                throw new RuntimeException("Exceeded max retries due to rate limiting");
                            }

                            logger.warn("Rate limited (429). Waiting {}s before retrying...", waitSeconds);
                            try {
                                Thread.sleep(Duration.ofSeconds(waitSeconds).toMillis());
                            } catch (InterruptedException ie) {
                                Thread.currentThread().interrupt();
                                throw new RuntimeException("Interrupted while waiting to retry after rate limit", ie);
                            }

                            continue; // retry
                        }

                        // other non-200 statuses
                        logger.error("Unexpected response status: {}. Body: {}", status, response.body());
                        throw new RuntimeException("Unexpected response status: " + status);

                    } catch (IOException | InterruptedException e) {
                        // For InterruptedException we rethrow; for IOException we can retry a few times
                        if (e instanceof InterruptedException) {
                            Thread.currentThread().interrupt();
                            throw new RuntimeException("Interrupted", e);
                        }
                        attempt++;
                        if (attempt > maxRetries) {
                            throw new RuntimeException("Failed to fetch users after retries", e);
                        }
                        long waitSeconds = Math.min(maxWaitSeconds, baseWaitSeconds * (1L << Math.min(attempt, 30)));
                        long jitter = ThreadLocalRandom.current().nextLong(0, Math.max(1, waitSeconds / 2));
                        waitSeconds = Math.min(maxWaitSeconds, waitSeconds + jitter);
                        logger.warn("Transient error fetching users: {}. Retrying in {}s (attempt {})", e.getMessage(), waitSeconds, attempt);
                        try {
                            Thread.sleep(Duration.ofSeconds(waitSeconds).toMillis());
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            throw new RuntimeException("Interrupted while waiting to retry", ie);
                        }
                    }
                }

                if (response == null) break; // should not happen

                // Parse the JSON array from the response
                JsonNode root = mapper.readTree(response.body());
                if (!root.isArray() || root.size() == 0) {
                    logger.info("No more users returned; exiting. Total exported: {}", total);
                    break;
                }

                for (JsonNode node : root) {
                    total++;

                    String userId = PaginationUtil.getNodeText(node, "id");
                    String userLogin = PaginationUtil.getNodeText(node, "profile/login");
                    String userFirstName = PaginationUtil.getNodeText(node, "profile/firstName");
                    String userLastName = PaginationUtil.getNodeText(node, "profile/lastName");
                    String userEmail = PaginationUtil.getNodeText(node, "profile/email");
                    String userStatus = PaginationUtil.getNodeText(node, "status");
                    String lastUpdated = PaginationUtil.getNodeText(node, "lastUpdated");
//                    "id","status","firstName","lastName","login","lastUpdated"

                    writeCsvLine(writer, userId, userStatus, userFirstName, userLastName, userEmail,lastUpdated);
                    fileUserCount++;

                    // rotate file when reaching usersPerFile
                    if (fileUserCount >= usersPerFile) {
                        closeWriter(writer);
                        fileIndex++;
                        fileUserCount = 0;
                        writer = openWriter(fileIndex);
                        writeCsvLine(writer, "id","status","firstName","lastName","login","lastUpdated");
                    }

                // Get all Link header values (may be empty)
                List<String> linksList = response.headers().allValues("Link");
                logger.debug("Link headers: {}", linksList);

                // Extract the 'after' cursor from the Link header (pass the list directly)
                Optional<String> nextAfter = PaginationUtil.extractAfterFromLink(linksList);
                if (nextAfter.isPresent()) {
                    afterCursor = nextAfter.get();
                    System.out.println("Next after cursor: " + afterCursor + " -- continuing...");
                } else {
                    System.out.println("No next page link found; finished. Total exported: " + total);
                    break;
                }
            }
        }

        } catch (Exception e) {
            logger.error("Fatal error: {}", e.getMessage(), e);
            e.printStackTrace();
        } finally {
            // ensure writer is closed
            try {
               if (writer != null) closeWriter(writer);
            } catch (IOException ioe) {
                System.err.println("Failed to close writer: " + ioe.getMessage());
            }
        }
    }

    private static BufferedWriter openWriter(int index) throws IOException {
        Path p = Path.of("users_" + index + ".csv");
        BufferedWriter w = Files.newBufferedWriter(p, StandardCharsets.UTF_8);
        return w;
    }

    private static void closeWriter(BufferedWriter w) throws IOException {
        if (w != null) {
            w.flush();
            w.close();
        }
    }

    private static void writeCsvLine(BufferedWriter w, String... cols) throws IOException {
        if (w == null) throw new IOException("Writer is null");
        for (int i = 0; i < cols.length; i++) {
            if (i > 0) w.write(',');
            w.write(escapeCsv(cols[i]));
        }
        w.write('\n');
    }

    private static String escapeCsv(String s) {
        if (s == null) return "";
        String replaced = s.replace("\"", "\"\"");
        return "\"" + replaced + "\"";
    }

}