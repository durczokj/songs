package com.songs.provider.youtube;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.songs.http.HttpClient;
import com.songs.model.AudioRef;
import com.songs.model.DownloadResult;
import com.songs.model.Track;
import com.songs.model.TrackResolution;
import com.songs.provider.youtube.YouTubeAudioProvider.CommandResult;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** Resolving with exclusions, and labelling dead links so callers can ask for another one. */
class YouTubeAudioProviderAlternativesTest {

  private static final String WATCH = "https://www.youtube.com/watch?v=";
  private static final Track TRACK = new Track("99 Luftballons", "Nena", null, null, null);

  private static YouTubeAudioProvider searchingFor(String... ids) {
    String json =
        List.of(ids).stream()
            .map(id -> "{\"videoId\":\"" + id + "\"}")
            .collect(Collectors.joining(",", "[", "]"));
    HttpClient search =
        new HttpClient() {
          @Override
          public String get(String uri, Duration timeout) {
            throw new UnsupportedOperationException();
          }

          @Override
          public String post(String uri, String jsonBody, Duration timeout) {
            return json;
          }
        };
    return new YouTubeAudioProvider(search, new YtDlpConfig());
  }

  private static AudioRef ref(String id) {
    return new AudioRef("youtube", WATCH + id);
  }

  @Test
  void resolveOnePicksTheTopResult() {
    TrackResolution resolution = searchingFor("aaaaaaaaaaa", "bbbbbbbbbbb").resolveOne(TRACK);

    TrackResolution.Resolved resolved =
        assertInstanceOf(TrackResolution.Resolved.class, resolution);
    assertEquals(ref("aaaaaaaaaaa"), resolved.ref());
  }

  @Test
  void resolveOneSkipsExcludedLinks() {
    TrackResolution resolution =
        searchingFor("aaaaaaaaaaa", "bbbbbbbbbbb", "ccccccccccc")
            .resolveOne(TRACK, Set.of(ref("aaaaaaaaaaa")));

    TrackResolution.Resolved resolved =
        assertInstanceOf(TrackResolution.Resolved.class, resolution);
    assertEquals(ref("bbbbbbbbbbb"), resolved.ref());
  }

  @Test
  void resolveOneOnlyConsidersTheTopResults() {
    TrackResolution resolution =
        searchingFor("aaaaaaaaaaa", "bbbbbbbbbbb", "ccccccccccc", "ddddddddddd")
            .resolveOne(TRACK, Set.of(ref("aaaaaaaaaaa"), ref("bbbbbbbbbbb"), ref("ccccccccccc")));

    TrackResolution.Failed failed = assertInstanceOf(TrackResolution.Failed.class, resolution);
    assertEquals("No other YouTube video found", failed.error());
  }

  @Test
  void downloadLabelsAnUnavailableVideoAsSourceUnavailable() {
    YouTubeAudioProvider provider =
        new YouTubeAudioProvider(
            null,
            new YtDlpConfig(),
            (command, timeout) ->
                new CommandResult(
                    false, 1, "", "ERROR: [youtube] aaaaaaaaaaa: This video is not available"),
            duration -> {},
            Duration.ZERO);

    DownloadResult result =
        provider.downloadOne(
            new TrackResolution.Resolved(TRACK, ref("aaaaaaaaaaa")), Path.of("/tmp"));

    DownloadResult.DownloadFailed failed =
        assertInstanceOf(DownloadResult.DownloadFailed.class, result);
    assertEquals(DownloadResult.Reason.SOURCE_UNAVAILABLE, failed.reason());
  }

  @Test
  void classifiesSourceUnavailableErrors() {
    assertTrue(YouTubeAudioProvider.isSourceUnavailable("ERROR: [youtube] x: Video unavailable"));
    assertTrue(YouTubeAudioProvider.isSourceUnavailable("ERROR: [youtube] x: Private video"));
    assertTrue(
        YouTubeAudioProvider.isSourceUnavailable(
            "ERROR: [youtube] x: The uploader has not made this video available in your country"));
    assertFalse(
        YouTubeAudioProvider.isSourceUnavailable(
            "ERROR: unable to download video data: HTTP Error 403: Forbidden"));
    assertFalse(YouTubeAudioProvider.isSourceUnavailable(null));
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
