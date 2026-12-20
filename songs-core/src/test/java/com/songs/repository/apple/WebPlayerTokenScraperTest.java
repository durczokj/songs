package com.songs.repository.apple;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class WebPlayerTokenScraperTest {

  private static final Instant NOW = Instant.ofEpochSecond(1_800_000_000L);

  @Test
  void findsBundlePathsInScriptTags() {
    String html =
        """
        <link rel="manifest" href="/manifest.json">
        <script type="module" crossorigin src="/assets/index~CWTSFbAeD8.js"></script>
        <script src="/includes/js-cdn/musickit/v3/musickit.js"></script>
        <script src="/assets/index~CWTSFbAeD8.js"></script>
        """;

    assertEquals(
        List.of("/assets/index~CWTSFbAeD8.js"), WebPlayerTokenScraper.findBundlePaths(html));
  }

  @Test
  void picksTheAmpWebPlayTokenAmongOtherJwts() {
    String other = jwt("{\"iss\":\"5IKPP2IECQ\",\"exp\":1900000000}");
    String webPlay = jwt("{\"iss\":\"AMPWebPlay\",\"exp\":1900000000}");
    String js = "const a=\"" + other + "\",Ga=\"" + webPlay + "\";";

    assertEquals(Optional.of(webPlay), WebPlayerTokenScraper.findWebPlayToken(js, NOW));
  }

  @Test
  void skipsExpiredTokens() {
    String expired = jwt("{\"iss\":\"AMPWebPlay\",\"exp\":1700000000}");
    String fresh = jwt("{\"iss\":\"AMPWebPlay\",\"exp\":1900000000}");

    assertEquals(
        Optional.of(fresh), WebPlayerTokenScraper.findWebPlayToken(expired + ";" + fresh, NOW));
    assertTrue(WebPlayerTokenScraper.findWebPlayToken(expired, NOW).isEmpty());
  }

  @Test
  void returnsEmptyWhenNoTokenPresent() {
    assertTrue(WebPlayerTokenScraper.findWebPlayToken("var x = 1;", NOW).isEmpty());
  }

  @Test
  void providerUsesScrapedTokenWithoutLaunchingBrowser() {
    String webPlay = jwt("{\"iss\":\"AMPWebPlay\",\"exp\":1900000000}");
    WebPlayerTokenScraper scraper =
        new WebPlayerTokenScraper() {
          @Override
          Optional<String> scrape(String playlistUri) {
            return Optional.of(webPlay);
          }
        };

    String token = new AppleMusicTokenProvider(scraper).captureToken("https://music.apple.com/x");

    assertEquals("Bearer " + webPlay, token);
  }

  private static String jwt(String payloadJson) {
    Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
    String header =
        encoder.encodeToString(
            "{\"typ\":\"JWT\",\"alg\":\"ES256\"}".getBytes(StandardCharsets.UTF_8));
    String payload = encoder.encodeToString(payloadJson.getBytes(StandardCharsets.UTF_8));
    return header + "." + payload + ".c2lnbmF0dXJl";
  }
}
