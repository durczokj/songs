package com.songs.repository.apple;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.options.WaitUntilState;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Obtains a bearer token for Apple Music's catalog API.
 *
 * <p>First reads the developer token embedded in the web player's JavaScript bundle over plain HTTP
 * (fast and deterministic). If that fails, falls back to loading the playlist page in headless
 * Chromium and sniffing the token off an outgoing catalog API request.
 */
public class AppleMusicTokenProvider {

  private static final Logger logger = LoggerFactory.getLogger(AppleMusicTokenProvider.class);
  private static final Pattern DEV_TOKEN = Pattern.compile("devToken=([^&]+)");
  private static final Pattern CATALOG_API_HOST =
      Pattern.compile("^https://amp-api[a-z0-9-]*\\.(?:music|media)\\.apple\\.com/");
  private static final long BROWSER_CAPTURE_TIMEOUT_MS = 20_000;
  private static final long BROWSER_POLL_INTERVAL_MS = 250;

  private final WebPlayerTokenScraper scraper;

  public AppleMusicTokenProvider() {
    this(new WebPlayerTokenScraper());
  }

  AppleMusicTokenProvider(WebPlayerTokenScraper scraper) {
    this.scraper = scraper;
  }

  /** Returns the "Bearer ..." token, or null if it could not be obtained. */
  public String captureToken(String playlistUri) {
    logger.info("Capturing Apple Music authorization token for {}", playlistUri);
    try {
      Optional<String> token = scraper.scrape(playlistUri);
      if (token.isPresent()) {
        logger.debug("Read Apple Music developer token from web player bundle");
        return "Bearer " + token.get();
      }
      logger.info("Web player bundle did not contain a token; falling back to headless browser");
    } catch (Exception e) {
      logger.info(
          "Could not read token from web player bundle ({}); falling back to headless browser",
          e.getMessage());
    }
    return captureWithBrowser(playlistUri);
  }

  private String captureWithBrowser(String playlistUri) {
    // Playwright's sync API cannot run inside an already-running event loop (e.g. tests),
    // so isolate it in its own thread.
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try {
      return executor.submit(() -> capture(playlistUri)).get();
    } catch (Exception e) {
      logger.warn(
          "Could not capture Apple Music authorization token for {}: {}",
          playlistUri,
          e.getMessage());
      return null;
    } finally {
      executor.shutdown();
    }
  }

  private String capture(String playlistUri) {
    AtomicReference<String> token = new AtomicReference<>();
    // Prevent Playwright 1.61+ from auto-downloading Firefox/WebKit; we only need Chromium.
    Playwright.CreateOptions options =
        new Playwright.CreateOptions().setEnv(Map.of("PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD", "1"));
    try (Playwright playwright = Playwright.create(options)) {
      Browser browser =
          playwright.chromium().launch(new BrowserType.LaunchOptions().setHeadless(true));
      Page page = browser.newPage();
      page.onRequest(
          request -> {
            if (token.get() != null) {
              return;
            }
            String url = request.url();
            if (CATALOG_API_HOST.matcher(url).find()) {
              String auth = request.headers().get("authorization");
              if (auth != null && auth.startsWith("Bearer ")) {
                token.compareAndSet(null, auth);
                logger.debug("Captured Apple Music authorization header");
                return;
              }
            }
            Matcher matcher = DEV_TOKEN.matcher(url);
            if (matcher.find()) {
              token.compareAndSet(null, "Bearer " + matcher.group(1));
              logger.debug("Captured Apple Music developer token from request URL");
            }
          });
      page.navigate(
          playlistUri, new Page.NavigateOptions().setWaitUntil(WaitUntilState.DOMCONTENTLOADED));
      long deadline = System.currentTimeMillis() + BROWSER_CAPTURE_TIMEOUT_MS;
      while (token.get() == null && System.currentTimeMillis() < deadline) {
        page.waitForTimeout(BROWSER_POLL_INTERVAL_MS);
      }
      browser.close();
    }
    if (token.get() == null) {
      logger.warn("Apple Music page did not expose an authorization token for {}", playlistUri);
    }
    return token.get();
  }
}
