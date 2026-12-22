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
import java.util.ArrayList;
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

  /** How many search results to keep: the best match plus fallbacks. */
  static final int MAX_CANDIDATES = 3;

  /** Attempts per video when YouTube fails with a transient error such as HTTP 403. */
  static final int MAX_ATTEMPTS_PER_VIDEO = 3;

  private static final Duration DEFAULT_RETRY_BACKOFF = Duration.ofSeconds(2);

  // Errors that usually succeed on a retry of the same video (throttling, flaky network).
  // Anything else (e.g. "This video is not available") is treated as permanent for that video.
  private static final Pattern TRANSIENT_ERROR =
      Pattern.compile(
          "HTTP Error (403|429|5\\d\\d)|timed out|Connection (reset|refused|aborted)"
              + "|Temporary failure in name resolution|IncompleteRead|Got error:",
          Pattern.CASE_INSENSITIVE);

  /** Runs an external command; abstracted so tests can simulate yt-dlp. */
  interface CommandRunner {
    CommandResult run(List<String> command, Duration timeout)
        throws IOException, InterruptedException;
  }

  record CommandResult(boolean timedOut, int exitCode, String stdout, String stderr) {}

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
      List<String> videoUrls = extractWatchUrls(response, MAX_CANDIDATES);
      if (videoUrls.isEmpty()) {
        logger.warn("No YouTube video found for {}", track);
        return new TrackResolution.Failed(track, "No YouTube video found");
      }
      logger.debug("Resolved {} to {}", track, videoUrls);
      List<AudioRef> refs = videoUrls.stream().map(url -> new AudioRef(name(), url)).toList();
      return new TrackResolution.Resolved(track, refs.get(0), refs.subList(1, refs.size()));
    } catch (IOException e) {
      logger.warn("YouTube search failed for {}: {}", track, e.getMessage());
      return new TrackResolution.Failed(track, "Search failed: " + e.getMessage());
    }
  }

  @Override
  public DownloadResult downloadOne(TrackResolution resolution, Path outputDir) {
    if (!(resolution instanceof TrackResolution.Resolved resolved)) {
      TrackResolution.Failed failed = (TrackResolution.Failed) resolution;
      logger.warn("Skipping download for unresolved track {}: {}", failed.track(), failed.error());
      return new DownloadResult.DownloadFailed(
          resolution, "Cannot download an unresolved track: " + failed.error());
    }
    logger.info("Downloading {} to {}", resolved.track(), outputDir);

    List<AudioRef> candidates = resolved.candidates();
    String lastError = null;
    for (int index = 0; index < candidates.size(); index++) {
      String url = candidates.get(index).url();
      if (index > 0) {
        logger.info(
            "Trying YouTube result {}/{} for {}: {}",
            index + 1,
            candidates.size(),
            resolved.track(),
            url);
      }
      for (int attempt = 1; attempt <= MAX_ATTEMPTS_PER_VIDEO; attempt++) {
        Attempt result;
        try {
          result = attemptDownload(url, outputDir);
        } catch (IOException e) {
          logger.warn("Could not start yt-dlp for {}: {}", resolved.track(), e.getMessage());
          return new DownloadResult.DownloadFailed(
              resolution, "Failed to start yt-dlp: " + e.getMessage());
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          logger.warn("Download interrupted for {}", resolved.track());
          return new DownloadResult.DownloadFailed(resolution, "Interrupted while downloading");
        }

        if (result.outputPath() != null) {
          logger.info("Downloaded {} to {}", resolved.track(), result.outputPath());
          return new DownloadResult.Downloaded(resolution, result.outputPath());
        }

        lastError = result.error();
        if (!result.transientError() || attempt == MAX_ATTEMPTS_PER_VIDEO) {
          logger.warn("yt-dlp failed for {} ({}): {}", resolved.track(), url, lastError);
          break;
        }
        Duration backoff = retryBackoff.multipliedBy(attempt);
        logger.info(
            "yt-dlp hit a transient error for {} (attempt {}/{}); retrying in {}s: {}",
            resolved.track(),
            attempt,
            MAX_ATTEMPTS_PER_VIDEO,
            backoff.toSeconds(),
            lastError);
        try {
          sleeper.sleep(backoff);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          return new DownloadResult.DownloadFailed(resolution, "Interrupted while downloading");
        }
      }
    }

    String error =
        candidates.size() == 1
            ? lastError
            : lastError + " (tried " + candidates.size() + " YouTube results)";
    return new DownloadResult.DownloadFailed(resolution, error);
  }

  private record Attempt(Path outputPath, String error, boolean transientError) {}

  private Attempt attemptDownload(String url, Path outputDir)
      throws IOException, InterruptedException {
    CommandResult result = runner.run(buildDownloadCommand(url, outputDir), config.timeout());
    if (result.timedOut()) {
      // A hung download is unlikely to recover quickly; move on rather than wait again.
      return new Attempt(null, "yt-dlp timed out after " + config.timeout(), false);
    }
    if (result.exitCode() != 0) {
      String stderr = result.stderr().trim();
      return new Attempt(
          null, "yt-dlp exited " + result.exitCode() + ": " + stderr, isTransient(stderr));
    }
    String filePath = lastNonBlankLine(result.stdout());
    if (filePath == null) {
      return new Attempt(null, "yt-dlp did not report an output file path", false);
    }
    return new Attempt(Path.of(filePath), null, false);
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
    List<String> urls = new ArrayList<>(ids.size());
    for (String id : ids) {
      urls.add(BASE_URL + "/watch?v=" + id);
    }
    return List.copyOf(urls);
  }

  private static CommandResult runProcess(List<String> command, Duration timeout)
      throws IOException, InterruptedException {
    Process process = new ProcessBuilder(command).start();
    // Drain both streams concurrently so a chatty process cannot block on a full pipe.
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
