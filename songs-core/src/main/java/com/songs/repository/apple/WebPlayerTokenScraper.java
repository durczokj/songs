package com.songs.repository.apple;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Reads the Apple Music web player's developer token straight out of its JavaScript bundle. The
 * playlist page references the bundle via a {@code <script src="/assets/index~*.js">} tag, and the
 * bundle embeds the token as a JWT literal issued by {@code AMPWebPlay}.
 */
class WebPlayerTokenScraper {

  private static final Logger logger = LoggerFactory.getLogger(WebPlayerTokenScraper.class);
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final Duration TIMEOUT = Duration.ofSeconds(20);
  private static final String USER_AGENT =
      "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko)"
          + " Chrome/131.0 Safari/537.36";
  private static final Pattern SCRIPT_SRC =
      Pattern.compile("<script[^>]+src=\"(/assets/[^\"]+\\.js)\"", Pattern.CASE_INSENSITIVE);
  private static final Pattern JWT =
      Pattern.compile("eyJ[A-Za-z0-9_-]+\\.eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+");
  private static final String WEB_PLAY_ISSUER = "AMPWebPlay";

  private final HttpClient httpClient;

  WebPlayerTokenScraper() {
    this(HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build());
  }

  WebPlayerTokenScraper(HttpClient httpClient) {
    this.httpClient = httpClient;
  }

  /** Returns the raw JWT (without the "Bearer " prefix), or empty if none was found. */
  Optional<String> scrape(String playlistUri) throws IOException {
    URI pageUri = URI.create(playlistUri);
    String html = get(pageUri);
    List<String> scripts = findBundlePaths(html);
    if (scripts.isEmpty()) {
      logger.debug("No /assets/*.js bundle referenced by {}", playlistUri);
      return Optional.empty();
    }
    for (String script : scripts) {
      URI scriptUri = pageUri.resolve(script);
      logger.debug("Scanning Apple Music web bundle {}", scriptUri);
      Optional<String> token = findWebPlayToken(get(scriptUri), Instant.now());
      if (token.isPresent()) {
        return token;
      }
    }
    return Optional.empty();
  }

  static List<String> findBundlePaths(String html) {
    Set<String> paths = new LinkedHashSet<>();
    Matcher matcher = SCRIPT_SRC.matcher(html);
    while (matcher.find()) {
      paths.add(matcher.group(1));
    }
    return new ArrayList<>(paths);
  }

  /**
   * Picks the unexpired JWT issued by {@code AMPWebPlay}; other JWTs in the bundle belong to
   * unrelated Apple services and are rejected by the catalog API.
   */
  static Optional<String> findWebPlayToken(String javascript, Instant now) {
    Matcher matcher = JWT.matcher(javascript);
    while (matcher.find()) {
      String jwt = matcher.group();
      JsonNode payload = decodePayload(jwt);
      if (payload == null || !WEB_PLAY_ISSUER.equals(payload.path("iss").asText())) {
        continue;
      }
      long exp = payload.path("exp").asLong(0);
      if (exp != 0 && Instant.ofEpochSecond(exp).isBefore(now)) {
        logger.debug("Skipping expired Apple Music web player token");
        continue;
      }
      return Optional.of(jwt);
    }
    return Optional.empty();
  }

  private static JsonNode decodePayload(String jwt) {
    try {
      String payload = jwt.split("\\.")[1];
      byte[] json = Base64.getUrlDecoder().decode(payload);
      return MAPPER.readTree(new String(json, StandardCharsets.UTF_8));
    } catch (IllegalArgumentException | IOException e) {
      return null;
    }
  }

  private String get(URI uri) throws IOException {
    HttpRequest request =
        HttpRequest.newBuilder(uri)
            .header("User-Agent", USER_AGENT)
            .header("Accept-Language", "en-US,en;q=0.9")
            .timeout(TIMEOUT)
            .GET()
            .build();
    HttpResponse<String> response;
    try {
      response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException("Interrupted while fetching " + uri, e);
    }
    if (response.statusCode() >= 400) {
      throw new IOException("HTTP " + response.statusCode() + " fetching " + uri);
    }
    return response.body();
  }
}
