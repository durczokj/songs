package com.songs.provider.youtube;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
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

  private static final Track TRACK = new Track("Angels", "Robbie Williams", null, null, null);
  private static final Path OUT = Path.of("/tmp/songs-test");
  private static final String URL = "https://www.youtube.com/watch?v=aaaaaaaaaaa";
  private static final String FORBIDDEN =
      "ERROR: unable to download video data: HTTP Error 403: Forbidden";
  private static final String UNAVAILABLE =
      "ERROR: [youtube] aaaaaaaaaaa: This video is not available";

  private final List<String> urlsTried = new ArrayList<>();
  private final List<Duration> sleeps = new ArrayList<>();
  private final Deque<CommandResult> scriptedResults = new ArrayDeque<>();

  // No HttpClient: downloading must never search.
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

  private static TrackResolution resolution() {
    return new TrackResolution.Resolved(TRACK, new AudioRef("youtube", URL));
  }

  private static CommandResult ok(String file) {
    return new CommandResult(false, 0, file + "\n", "");
  }

  private static CommandResult fail(String stderr) {
    return new CommandResult(false, 1, "", stderr);
  }

  @Test
  void downloadsOnTheFirstAttemptWithoutWaiting() {
    scriptedResults.add(ok("/tmp/a.mp3"));

    DownloadResult result = provider().downloadOne(resolution(), OUT);

    assertInstanceOf(DownloadResult.Downloaded.class, result);
    assertEquals(List.of(URL), urlsTried);
    assertTrue(sleeps.isEmpty());
  }

  @Test
  void retriesTheSameLinkAfterATransient403() {
    scriptedResults.addAll(List.of(fail(FORBIDDEN), fail(FORBIDDEN), ok("/tmp/a.mp3")));

    TrackResolution resolution = resolution();
    DownloadResult result = provider().downloadOne(resolution, OUT);

    DownloadResult.Downloaded downloaded =
        assertInstanceOf(DownloadResult.Downloaded.class, result);
    assertEquals(Path.of("/tmp/a.mp3"), downloaded.outputPath());
    assertSame(resolution, downloaded.resolution(), "the result is for the resolution passed in");
    assertEquals(List.of(URL, URL, URL), urlsTried);
    assertEquals(List.of(Duration.ofSeconds(2), Duration.ofSeconds(4)), sleeps);
  }

  @Test
  void givesUpAfterMaxAttemptsAndReportsTheLastError() {
    scriptedResults.addAll(List.of(fail(FORBIDDEN), fail(FORBIDDEN), fail(FORBIDDEN)));

    DownloadResult result = provider().downloadOne(resolution(), OUT);

    DownloadResult.DownloadFailed failed =
        assertInstanceOf(DownloadResult.DownloadFailed.class, result);
    assertEquals("yt-dlp exited 1: " + FORBIDDEN, failed.error());
    assertEquals(YouTubeAudioProvider.MAX_ATTEMPTS, urlsTried.size());
    assertEquals(2, sleeps.size());
  }

  @Test
  void doesNotRetryAPermanentError() {
    scriptedResults.add(fail(UNAVAILABLE));

    DownloadResult result = provider().downloadOne(resolution(), OUT);

    DownloadResult.DownloadFailed failed =
        assertInstanceOf(DownloadResult.DownloadFailed.class, result);
    assertEquals("yt-dlp exited 1: " + UNAVAILABLE, failed.error());
    assertEquals(1, urlsTried.size());
    assertTrue(sleeps.isEmpty());
  }

  @Test
  void doesNotRetryATimeout() {
    scriptedResults.add(new CommandResult(true, -1, "", ""));

    DownloadResult result = provider().downloadOne(resolution(), OUT);

    DownloadResult.DownloadFailed failed =
        assertInstanceOf(DownloadResult.DownloadFailed.class, result);
    assertTrue(failed.error().startsWith("yt-dlp timed out"));
    assertEquals(1, urlsTried.size());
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
}
