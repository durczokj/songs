package com.songs.provider.youtube;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.songs.model.AudioRef;
import com.songs.model.DownloadResult;
import com.songs.model.Track;
import com.songs.model.TrackResolution;
import com.songs.provider.youtube.YouTubeAudioProvider.CommandResult;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import org.junit.jupiter.api.Test;

class YouTubeAudioProviderDownloadTest {

  private static final Track TRACK = new Track("99 Luftballons", "Nena", null, null, null);
  private static final Path OUT = Path.of("/tmp/songs-test");
  private static final String FORBIDDEN =
      "ERROR: unable to download video data: HTTP Error 403: Forbidden";
  private static final String UNAVAILABLE = "ERROR: [youtube] aaa: This video is not available";

  private final List<String> urlsTried = new ArrayList<>();
  private final List<Duration> sleeps = new ArrayList<>();
  private final Deque<CommandResult> scriptedResults = new ArrayDeque<>();

  private YouTubeAudioProvider provider() {
    return new YouTubeAudioProvider(
        null,
        new YtDlpConfig(),
        (command, timeout) -> {
          urlsTried.add(command.get(command.size() - 1));
          return scriptedResults.removeFirst();
        },
        sleeps::add,
        Duration.ofSeconds(2));
  }

  private static TrackResolution resolution(String... ids) {
    List<AudioRef> refs = new ArrayList<>();
    for (String id : ids) {
      refs.add(new AudioRef("youtube", "https://www.youtube.com/watch?v=" + id));
    }
    return new TrackResolution.Resolved(TRACK, refs.get(0), refs.subList(1, refs.size()));
  }

  private static CommandResult ok(String file) {
    return new CommandResult(false, 0, file + "\n", "");
  }

  private static CommandResult fail(String stderr) {
    return new CommandResult(false, 1, "", stderr);
  }

  @Test
  void retriesTheSameVideoAfterATransient403() {
    scriptedResults.addAll(List.of(fail(FORBIDDEN), fail(FORBIDDEN), ok("/tmp/aaa.mp3")));

    DownloadResult result = provider().downloadOne(resolution("aaa", "bbb"), OUT);

    DownloadResult.Downloaded downloaded =
        assertInstanceOf(DownloadResult.Downloaded.class, result);
    assertEquals(Path.of("/tmp/aaa.mp3"), downloaded.outputPath());
    assertEquals(3, urlsTried.size());
    assertTrue(urlsTried.stream().allMatch(url -> url.endsWith("aaa")));
    assertEquals(List.of(Duration.ofSeconds(2), Duration.ofSeconds(4)), sleeps);
  }

  @Test
  void fallsBackToTheNextResultWhenAVideoIsUnavailable() {
    scriptedResults.addAll(List.of(fail(UNAVAILABLE), ok("/tmp/bbb.mp3")));

    DownloadResult result = provider().downloadOne(resolution("aaa", "bbb", "ccc"), OUT);

    DownloadResult.Downloaded downloaded =
        assertInstanceOf(DownloadResult.Downloaded.class, result);
    assertEquals(Path.of("/tmp/bbb.mp3"), downloaded.outputPath());
    assertEquals(
        List.of("https://www.youtube.com/watch?v=aaa", "https://www.youtube.com/watch?v=bbb"),
        urlsTried);
    assertTrue(sleeps.isEmpty(), "permanent errors must not be retried");
  }

  @Test
  void movesToTheNextResultOnceTransientRetriesAreExhausted() {
    scriptedResults.addAll(
        List.of(fail(FORBIDDEN), fail(FORBIDDEN), fail(FORBIDDEN), ok("/tmp/bbb.mp3")));

    DownloadResult result = provider().downloadOne(resolution("aaa", "bbb"), OUT);

    assertInstanceOf(DownloadResult.Downloaded.class, result);
    assertEquals(4, urlsTried.size());
    assertTrue(urlsTried.get(3).endsWith("bbb"));
  }

  @Test
  void reportsTheLastErrorWhenEveryResultFails() {
    scriptedResults.addAll(List.of(fail(UNAVAILABLE), fail(UNAVAILABLE), fail(UNAVAILABLE)));

    DownloadResult result = provider().downloadOne(resolution("aaa", "bbb", "ccc"), OUT);

    DownloadResult.DownloadFailed failed =
        assertInstanceOf(DownloadResult.DownloadFailed.class, result);
    assertEquals("yt-dlp exited 1: " + UNAVAILABLE + " (tried 3 YouTube results)", failed.error());
  }

  @Test
  void keepsTheOriginalErrorFormatForASingleResult() {
    scriptedResults.add(fail(UNAVAILABLE));

    DownloadResult result = provider().downloadOne(resolution("aaa"), OUT);

    DownloadResult.DownloadFailed failed =
        assertInstanceOf(DownloadResult.DownloadFailed.class, result);
    assertEquals("yt-dlp exited 1: " + UNAVAILABLE, failed.error());
  }

  @Test
  void doesNotRetryATimedOutDownload() {
    scriptedResults.addAll(List.of(new CommandResult(true, -1, "", ""), ok("/tmp/bbb.mp3")));

    DownloadResult result = provider().downloadOne(resolution("aaa", "bbb"), OUT);

    assertInstanceOf(DownloadResult.Downloaded.class, result);
    assertEquals(2, urlsTried.size());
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
        List.of(
            "https://www.youtube.com/watch?v=aaaaaaaaaaa",
            "https://www.youtube.com/watch?v=bbbbbbbbbbb",
            "https://www.youtube.com/watch?v=ccccccccccc"),
        YouTubeAudioProvider.extractWatchUrls(json, 3));
  }
}
