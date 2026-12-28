package com.songs.provider.youtube;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.songs.model.AudioRef;
import com.songs.model.DownloadResult;
import com.songs.model.Track;
import com.songs.model.TrackResolution;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

// Shells out to the real yt-dlp binary and downloads a real file; excluded from the
// default `mvn test` run. Run with: mvn test -DexcludedGroups=
@Tag("integration")
class YouTubeAudioProviderIntegrationTest {

  @Test
  void downloadsARealTrackWithYtDlp(@org.junit.jupiter.api.io.TempDir Path tempDir)
      throws Exception {
    assumeTrue(isYtDlpAvailable(), "yt-dlp is not installed on this machine");

    YouTubeAudioProvider provider = new YouTubeAudioProvider(null, new YtDlpConfig());
    Track track = new Track("99 Luftballons", "Nena", null, null, null);
    // Fpu5a0Bl8eY (the old fixture) is no longer playable from every region; TMSlTQmDLx4 is.
    TrackResolution resolution =
        new TrackResolution.Resolved(
            track, new AudioRef("youtube", "https://www.youtube.com/watch?v=TMSlTQmDLx4"));

    DownloadResult result = provider.downloadOne(resolution, tempDir);

    DownloadResult.Downloaded downloaded =
        assertInstanceOf(DownloadResult.Downloaded.class, result);
    assertTrue(
        java.nio.file.Files.isRegularFile(downloaded.outputPath()),
        "downloaded file should exist on disk");
    assertTrue(
        downloaded.outputPath().toString().endsWith(".mp3"), "downloaded file should be an mp3");
  }

  @Test
  void fetcherFallsBackWhenTheTopSearchResultIsUnavailable(
      @org.junit.jupiter.api.io.TempDir Path tempDir) {
    assumeTrue(isYtDlpAvailable(), "yt-dlp is not installed on this machine");

    // Its top search result (Fpu5a0Bl8eY) is not playable from every region; if it is from
    // yours, this still passes, it just will not exercise the fallback.
    YouTubeAudioProvider provider =
        new YouTubeAudioProvider(new com.songs.http.JdkHttpClient(), new YtDlpConfig());
    Track track = new Track("99 Luftballons", "Nena", null, null, null);

    List<DownloadResult> results =
        new com.songs.provider.AudioFetcher(provider, 1).fetch(List.of(track), tempDir);

    DownloadResult.Downloaded downloaded =
        assertInstanceOf(DownloadResult.Downloaded.class, results.get(0));
    assertTrue(java.nio.file.Files.isRegularFile(downloaded.outputPath()));
  }

  private static boolean isYtDlpAvailable() {
    try {
      Process process =
          new ProcessBuilder("yt-dlp", "--version")
              .redirectOutput(ProcessBuilder.Redirect.DISCARD)
              .redirectError(ProcessBuilder.Redirect.DISCARD)
              .start();
      return process.waitFor() == 0;
    } catch (IOException e) {
      return false;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    }
  }
}
