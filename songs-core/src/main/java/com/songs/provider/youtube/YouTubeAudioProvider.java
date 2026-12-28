package com.songs.provider.youtube;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.songs.http.HttpClient;
import com.songs.model.AudioRef;
import com.songs.model.DownloadResult;
import com.songs.model.Track;
import com.songs.model.TrackResolution;
import com.songs.provider.AudioProvider;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class YouTubeAudioProvider implements AudioProvider {

  private static final String BASE_URL = "https://www.youtube.com";
  private static final String INNERTUBE_SEARCH_URL =
      "https://www.youtube.com/youtubei/v1/search?prettyPrint=false";
  private static final Duration SEARCH_TIMEOUT = Duration.ofSeconds(15);
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final Logger logger = LoggerFactory.getLogger(YouTubeAudioProvider.class);

  private static final Pattern VIDEO_ID =
      Pattern.compile("\"videoId\"\\s*:\\s*\"([a-zA-Z0-9_-]{11})\"");

  /** Attempts per download when yt-dlp fails with a transient error such as HTTP 403. */
  static final int MAX_ATTEMPTS = 3;

  private static final Duration DEFAULT_RETRY_BACKOFF = Duration.ofSeconds(2);

  // yt-dlp errors that usually succeed when the same video is retried shortly after
  // (throttling, flaky network). Anything else is returned to the caller unchanged.
  private static final Pattern TRANSIENT_ERROR =
      Pattern.compile(
          "HTTP Error (403|429|5\\d\\d)|timed out|Connection (reset|refused|aborted)"
              + "|Temporary failure in name resolution|IncompleteRead|Got error:",
          Pattern.CASE_INSENSITIVE);

  // yt-dlp errors meaning this particular video will not play for us; a different video might.
  private static final Pattern SOURCE_UNAVAILABLE_ERROR =
      Pattern.compile(
          "Video unavailable|This video is not available|Private video|has been removed"
              + "|not made this video available in your country|available to this channel's members"
              + "|Sign in to confirm your age",
          Pattern.CASE_INSENSITIVE);

  /** How many top search results {@link #resolveOne(Track, Set)} may choose from. */
  static final int MAX_RESULTS_CONSIDERED = 3;

  /** Runs an external command; abstracted so tests can simulate yt-dlp. */
  interface CommandRunner {
    CommandResult run(List<String> command, Duration timeout)
        throws IOException, InterruptedException;
  }

  record CommandResult(boolean timedOut, int exitCode, String stdout, String stderr) {}

  /** Waits between retries; abstracted so tests do not sleep. */
  interface Sleeper {
    void sleep(Duration duration) throws InterruptedException;
  }

  private final HttpClient httpClient;
  private final YtDlpConfig config;
  private final CommandRunner runner;
  private final Sleeper sleeper;
  private final Duration retryBackoff;

  public YouTubeAudioProvider(HttpClient httpClient, YtDlpConfig config) {
    this(
        httpClient,
        config,
        YouTubeAudioProvider::runProcess,
        duration -> Thread.sleep(duration.toMillis()),
        DEFAULT_RETRY_BACKOFF);
  }

  YouTubeAudioProvider(
      HttpClient httpClient,
      YtDlpConfig config,
      CommandRunner runner,
      Sleeper sleeper,
      Duration retryBackoff) {
    this.httpClient = httpClient;
    this.config = config;
    this.runner = runner;
    this.sleeper = sleeper;
    this.retryBackoff = retryBackoff;
  }

  @Override
  public String name() {
    return "youtube";
  }

  @Override
  public TrackResolution resolveOne(Track track) {
    return resolveOne(track, Set.of());
  }

  /**
   * Picks the highest-ranked search result not in {@code excluding}. Only the top {@link
   * #MAX_RESULTS_CONSIDERED} results are considered, because lower ones are often unrelated videos.
   */
  @Override
  public TrackResolution resolveOne(Track track, Set<AudioRef> excluding) {
    String query = buildSearchQuery(track);
    logger.debug("Searching YouTube for {}", query);
    try {
      String jsonPayload =
          MAPPER.writeValueAsString(
              Map.of(
                  "context",
                  Map.of(
                      "client",
                      Map.of(
                          "clientName", "WEB",
                          "clientVersion", "2.20240101.00.00",
                          "hl", "en",
                          "gl", "US")),
                  "query",
                  query));
      String response = httpClient.post(INNERTUBE_SEARCH_URL, jsonPayload, SEARCH_TIMEOUT);
      List<String> videoUrls = extractWatchUrls(response, MAX_RESULTS_CONSIDERED);
      if (videoUrls.isEmpty()) {
        logger.warn("No YouTube video found for {}", track);
        return new TrackResolution.Failed(track, "No YouTube video found");
      }
      for (String videoUrl : videoUrls) {
        AudioRef ref = new AudioRef(name(), videoUrl);
        if (!excluding.contains(ref)) {
          logger.debug("Resolved {} to {}", track, videoUrl);
          return new TrackResolution.Resolved(track, ref);
        }
      }
      logger.warn("No other YouTube video found for {}", track);
      return new TrackResolution.Failed(track, "No other YouTube video found");
    } catch (IOException e) {
      logger.warn("YouTube search failed for {}: {}", track, e.getMessage());
      return new TrackResolution.Failed(track, "Search failed: " + e.getMessage());
    }
  }

  /**
   * Downloads the resolved link. Transient yt-dlp failures (e.g. HTTP 403 throttling) are retried
   * on the same link with a growing backoff; this method never picks a different link.
   */
  @Override
  public DownloadResult downloadOne(TrackResolution resolution, Path outputDir) {
    if (!(resolution instanceof TrackResolution.Resolved resolved)) {
      TrackResolution.Failed failed = (TrackResolution.Failed) resolution;
      logger.warn("Skipping download for unresolved track {}: {}", failed.track(), failed.error());
      return new DownloadResult.DownloadFailed(
          resolution, "Cannot download an unresolved track: " + failed.error());
    }
    logger.info("Downloading {} to {}", resolved.track(), outputDir);
    List<String> command = buildDownloadCommand(resolved.ref().url(), outputDir);

    try {
      for (int attempt = 1; ; attempt++) {
        CommandResult result = runner.run(command, config.timeout());

        if (result.timedOut()) {
          logger.warn("yt-dlp timed out for {}", resolved.track());
          return new DownloadResult.DownloadFailed(
              resolution, "yt-dlp timed out after " + config.timeout());
        }

        if (result.exitCode() == 0) {
          String filePath = lastNonBlankLine(result.stdout());
          if (filePath == null) {
            logger.warn("yt-dlp did not report an output file for {}", resolved.track());
            return new DownloadResult.DownloadFailed(
                resolution, "yt-dlp did not report an output file path");
          }
          Path outputPath = Path.of(filePath);
          logger.info("Downloaded {} to {}", resolved.track(), outputPath);
          return new DownloadResult.Downloaded(resolution, outputPath);
        }

        String error = "yt-dlp exited " + result.exitCode() + ": " + result.stderr().trim();
        if (!isTransient(result.stderr()) || attempt == MAX_ATTEMPTS) {
          logger.warn(
              "yt-dlp failed for {} with exit code {}", resolved.track(), result.exitCode());
          DownloadResult.Reason reason =
              isSourceUnavailable(result.stderr())
                  ? DownloadResult.Reason.SOURCE_UNAVAILABLE
                  : DownloadResult.Reason.OTHER;
          return new DownloadResult.DownloadFailed(resolution, error, reason);
        }

        Duration backoff = retryBackoff.multipliedBy(attempt);
        logger.info(
            "yt-dlp hit a transient error for {} (attempt {}/{}); retrying in {}s: {}",
            resolved.track(),
            attempt,
            MAX_ATTEMPTS,
            backoff.toSeconds(),
            error);
        sleeper.sleep(backoff);
      }
    } catch (IOException e) {
      logger.warn("Could not start yt-dlp for {}: {}", resolved.track(), e.getMessage());
      return new DownloadResult.DownloadFailed(
          resolution, "Failed to start yt-dlp: " + e.getMessage());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      logger.warn("Download interrupted for {}", resolved.track());
      return new DownloadResult.DownloadFailed(resolution, "Interrupted while downloading");
    }
  }

  private List<String> buildDownloadCommand(String url, Path outputDir) {
    return List.of(
        config.binaryPath(),
        "--quiet",
        "--no-warnings",
        "-x",
        "--audio-format",
        "mp3",
        "-o",
        outputDir.resolve(config.outputTemplate()).toString(),
        "--print",
        "after_move:filepath",
        url);
  }

  static boolean isTransient(String stderr) {
    return stderr != null && TRANSIENT_ERROR.matcher(stderr).find();
  }

  static boolean isSourceUnavailable(String stderr) {
    return stderr != null && SOURCE_UNAVAILABLE_ERROR.matcher(stderr).find();
  }

  // Package-private for testing without network.
  static String buildSearchQuery(Track track) {
    return track.title() + " " + track.artist() + " official audio";
  }

  // Package-private so the fixture-based test can exercise it without network.
  static String extractFirstWatchUrl(String content) {
    List<String> urls = extractWatchUrls(content, 1);
    return urls.isEmpty() ? null : urls.get(0);
  }

  /** Distinct watch URLs in search-result order, at most {@code limit}. */
  static List<String> extractWatchUrls(String content, int limit) {
    if (content == null || content.isBlank()) {
      return List.of();
    }
    Set<String> ids = new LinkedHashSet<>();
    Matcher videoIdMatcher = VIDEO_ID.matcher(content);
    while (ids.size() < limit && videoIdMatcher.find()) {
      ids.add(videoIdMatcher.group(1));
    }
    return ids.stream().map(id -> BASE_URL + "/watch?v=" + id).toList();
  }

  private static CommandResult runProcess(List<String> command, Duration timeout)
      throws IOException, InterruptedException {
    Process process = new ProcessBuilder(command).start();
    // Drain both streams while the process runs so a chatty process cannot block on a full pipe.
    CompletableFuture<String> stdout = readAsync(process.getInputStream());
    CompletableFuture<String> stderr = readAsync(process.getErrorStream());
    if (!process.waitFor(timeout.toSeconds(), TimeUnit.SECONDS)) {
      process.destroyForcibly();
      return new CommandResult(true, -1, "", "");
    }
    try {
      return new CommandResult(false, process.exitValue(), stdout.get(), stderr.get());
    } catch (ExecutionException e) {
      throw new IOException("Could not read yt-dlp output", e.getCause());
    }
  }

  private static CompletableFuture<String> readAsync(InputStream in) {
    CompletableFuture<String> future = new CompletableFuture<>();
    // A virtual thread per stream: blocking reads never starve a shared pool.
    Thread.ofVirtual()
        .start(
            () -> {
              try (in) {
                future.complete(new String(in.readAllBytes(), StandardCharsets.UTF_8));
              } catch (IOException e) {
                future.completeExceptionally(e);
              }
            });
    return future;
  }

  private static String lastNonBlankLine(String text) {
    String result = null;
    for (String line : text.lines().toList()) {
      if (!line.isBlank()) {
        result = line.trim();
      }
    }
    return result;
  }
}
