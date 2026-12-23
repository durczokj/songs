package com.songs.provider.youtube;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.songs.http.HttpClient;
import com.songs.model.AudioRef;
import com.songs.model.DownloadResult;
import com.songs.model.Track;
import com.songs.model.TrackResolution;
import com.songs.provider.youtube.YouTubeAudioProvider.CommandResult;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class YouTubeAudioProviderDownloadTest {

  private static final Track TRACK = new Track("99 Luftballons", "Nena", null, null, null);
  private static final Path OUT = Path.of("/tmp/songs-test");
  private static final String WATCH = "https://www.youtube.com/watch?v=";
  private static final String FORBIDDEN =
      "ERROR: unable to download video data: HTTP Error 403: Forbidden";
  private static final String UNAVAILABLE =
      "ERROR: [youtube] aaaaaaaaaaa: This video is not available";

  private final List<String> urlsTried = new ArrayList<>();
  private final List<Duration> sleeps = new ArrayList<>();
  private final Deque<CommandResult> scriptedResults = new ArrayDeque<>();
  private List<String> searchResultIds = List.of();
  private boolean searchFails;
  private int searches;

  private YouTubeAudioProvider provider() {
    HttpClient search =
        new HttpClient() {
          @Override
          public String get(String uri, Duration timeout) {
            throw new UnsupportedOperationException();
          }

          @Override
          public String post(String uri, String jsonBody, Duration timeout) throws IOException {
            searches++;
            if (searchFails) {
              throw new IOException("search down");
            }
            return searchResultIds.stream()
                .map(id -> "{\"videoId\":\"" + id + "\"}")
                .collect(Collectors.joining(",", "[", "]"));
          }
        };
    return new YouTubeAudioProvider(
        search,
        new YtDlpConfig(),
        (command, timeout) -> {
          urlsTried.add(command.get(command.size() - 1).replace(WATCH, ""));
          return scriptedResults.removeFirst();
        },
        sleeps::add,
        Duration.ofSeconds(2));
  }

  private static TrackResolution resolved(String id) {
    return new TrackResolution.Resolved(TRACK, new AudioRef("youtube", WATCH + id));
  }

  private static CommandResult ok(String file) {
    return new CommandResult(false, 0, file + "\n", "");
  }

  private static CommandResult fail(String stderr) {
    return new CommandResult(false, 1, "", stderr);
  }

  @Test
  void retriesTheSameVideoAfterATransient403WithoutSearchingAgain() {
    scriptedResults.addAll(List.of(fail(FORBIDDEN), fail(FORBIDDEN), ok("/tmp/a.mp3")));

    TrackResolution resolution = resolved("aaaaaaaaaaa");
    DownloadResult result = provider().downloadOne(resolution, OUT);

    DownloadResult.Downloaded downloaded =
        assertInstanceOf(DownloadResult.Downloaded.class, result);
    assertEquals(Path.of("/tmp/a.mp3"), downloaded.outputPath());
    assertSame(resolution, downloaded.resolution());
    assertEquals(List.of("aaaaaaaaaaa", "aaaaaaaaaaa", "aaaaaaaaaaa"), urlsTried);
    assertEquals(List.of(Duration.ofSeconds(2), Duration.ofSeconds(4)), sleeps);
    assertEquals(0, searches, "a working link must not trigger a re-search");
  }

  @Test
  void searchesAgainAndUsesTheNextResultWhenTheVideoIsUnavailable() {
    searchResultIds = List.of("aaaaaaaaaaa", "bbbbbbbbbbb", "ccccccccccc");
    scriptedResults.addAll(List.of(fail(UNAVAILABLE), ok("/tmp/b.mp3")));

    DownloadResult result = provider().downloadOne(resolved("aaaaaaaaaaa"), OUT);

    DownloadResult.Downloaded downloaded =
        assertInstanceOf(DownloadResult.Downloaded.class, result);
    assertEquals(List.of("aaaaaaaaaaa", "bbbbbbbbbbb"), urlsTried);
    assertTrue(sleeps.isEmpty(), "permanent errors must not be retried");
    assertEquals(1, searches);
    TrackResolution.Resolved used =
        assertInstanceOf(TrackResolution.Resolved.class, downloaded.resolution());
    assertEquals(WATCH + "bbbbbbbbbbb", used.ref().url(), "reports the link that worked");
  }

  @Test
  void movesToAnotherResultOnceTransientRetriesAreExhausted() {
    searchResultIds = List.of("aaaaaaaaaaa", "bbbbbbbbbbb");
    scriptedResults.addAll(
        List.of(fail(FORBIDDEN), fail(FORBIDDEN), fail(FORBIDDEN), ok("/tmp/b.mp3")));

    DownloadResult result = provider().downloadOne(resolved("aaaaaaaaaaa"), OUT);

    assertInstanceOf(DownloadResult.Downloaded.class, result);
    assertEquals(4, urlsTried.size());
    assertEquals("bbbbbbbbbbb", urlsTried.get(3));
  }

  @Test
  void triesAtMostThreeResultsAndReportsTheLastError() {
    searchResultIds = List.of("aaaaaaaaaaa", "bbbbbbbbbbb", "ccccccccccc", "ddddddddddd");
    scriptedResults.addAll(List.of(fail(UNAVAILABLE), fail(UNAVAILABLE), fail(UNAVAILABLE)));

    DownloadResult result = provider().downloadOne(resolved("aaaaaaaaaaa"), OUT);

    DownloadResult.DownloadFailed failed =
        assertInstanceOf(DownloadResult.DownloadFailed.class, result);
    assertEquals(List.of("aaaaaaaaaaa", "bbbbbbbbbbb", "ccccccccccc"), urlsTried);
    assertEquals("yt-dlp exited 1: " + UNAVAILABLE + " (tried 3 YouTube results)", failed.error());
    assertEquals(1, searches, "searches again at most once per track");
  }

  @Test
  void keepsTheOriginalErrorWhenSearchFindsNothingElse() {
    searchResultIds = List.of("aaaaaaaaaaa");
    scriptedResults.add(fail(UNAVAILABLE));

    DownloadResult result = provider().downloadOne(resolved("aaaaaaaaaaa"), OUT);

    DownloadResult.DownloadFailed failed =
        assertInstanceOf(DownloadResult.DownloadFailed.class, result);
    assertEquals("yt-dlp exited 1: " + UNAVAILABLE, failed.error());
  }

  @Test
  void keepsTheOriginalErrorWhenTheFallbackSearchFails() {
    searchFails = true;
    scriptedResults.add(fail(UNAVAILABLE));

    DownloadResult result = provider().downloadOne(resolved("aaaaaaaaaaa"), OUT);

    DownloadResult.DownloadFailed failed =
        assertInstanceOf(DownloadResult.DownloadFailed.class, result);
    assertEquals("yt-dlp exited 1: " + UNAVAILABLE, failed.error());
    assertEquals(List.of("aaaaaaaaaaa"), urlsTried);
  }

  @Test
  void doesNotRetryATimedOutDownload() {
    searchResultIds = List.of("aaaaaaaaaaa", "bbbbbbbbbbb");
    scriptedResults.addAll(List.of(new CommandResult(true, -1, "", ""), ok("/tmp/b.mp3")));

    DownloadResult result = provider().downloadOne(resolved("aaaaaaaaaaa"), OUT);

    assertInstanceOf(DownloadResult.Downloaded.class, result);
    assertEquals(List.of("aaaaaaaaaaa", "bbbbbbbbbbb"), urlsTried);
    assertTrue(sleeps.isEmpty());
  }

  @Test
  void classifiesTransientErrors() {
    assertTrue(YouTubeAudioProvider.isTransient(FORBIDDEN));
    assertTrue(YouTubeAudioProvider.isTransient("ERROR: HTTP Error 429: Too Many Requests"));
    assertTrue(YouTubeAudioProvider.isTransient("ERROR: HTTP Error 503: Service Unavailable"));
    assertTrue(YouTubeAudioProvider.isTransient("ERROR: The read operation timed out"));
    assertFalse(YouTubeAudioProvider.isTransient(UNAVAILABLE));
    assertFalse(YouTubeAudioProvider.isTransient("ERROR: [youtube] x: Private video"));
    assertFalse(YouTubeAudioProvider.isTransient(null));
  }

  @Test
  void extractWatchUrlsReturnsDistinctIdsInOrderUpToTheLimit() {
    String json =
        """
        {"videoId":"aaaaaaaaaaa"},{"videoId":"aaaaaaaaaaa"},{"videoId":"bbbbbbbbbbb"},
        {"videoId":"ccccccccccc"},{"videoId":"ddddddddddd"}
        """;

    assertEquals(
        List.of(WATCH + "aaaaaaaaaaa", WATCH + "bbbbbbbbbbb", WATCH + "ccccccccccc"),
        YouTubeAudioProvider.extractWatchUrls(json, 3));
  }
}
