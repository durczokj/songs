package com.songs.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.songs.model.AudioRef;
import com.songs.model.DownloadResult;
import com.songs.model.Track;
import com.songs.model.TrackResolution;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class AudioFetcherTest {

  private static final Path OUT = Path.of("/tmp/songs-test");
  private static final Track LUFTBALLONS = new Track("99 Luftballons", "Nena", null, null, null);
  private static final Track AFRICA = new Track("Africa", "Toto", null, null, null);

  @Test
  void downloadsEachTrackOnceWhenEverythingWorks() {
    FakeProvider provider = new FakeProvider();
    provider.links.put(AFRICA, List.of("africa-1"));

    List<DownloadResult> results = new AudioFetcher(provider, 2).fetch(List.of(AFRICA), OUT);

    assertInstanceOf(DownloadResult.Downloaded.class, results.get(0));
    assertEquals(List.of("africa-1"), provider.downloadedLinks);
    assertTrue(provider.exclusionsSeen.isEmpty(), "no re-resolve when the first link works");
  }

  @Test
  void resolvesAgainExcludingTheUnavailableLinkAndDownloadsTheAlternative() {
    FakeProvider provider = new FakeProvider();
    provider.links.put(LUFTBALLONS, List.of("dead", "alive"));
    provider.unavailable.add("dead");

    List<DownloadResult> results = new AudioFetcher(provider, 2).fetch(List.of(LUFTBALLONS), OUT);

    DownloadResult.Downloaded downloaded =
        assertInstanceOf(DownloadResult.Downloaded.class, results.get(0));
    TrackResolution.Resolved used =
        assertInstanceOf(TrackResolution.Resolved.class, downloaded.resolution());
    assertEquals("alive", used.ref().url(), "the result names the link that was downloaded");
    assertEquals(List.of("dead", "alive"), provider.downloadedLinks);
    assertEquals(List.of(Set.of(ref("dead"))), provider.exclusionsSeen);
  }

  @Test
  void doesNotResolveAgainForFailuresOtherThanSourceUnavailable() {
    FakeProvider provider = new FakeProvider();
    provider.links.put(AFRICA, List.of("broken", "other"));
    provider.otherFailures.add("broken");

    List<DownloadResult> results = new AudioFetcher(provider, 2).fetch(List.of(AFRICA), OUT);

    DownloadResult.DownloadFailed failed =
        assertInstanceOf(DownloadResult.DownloadFailed.class, results.get(0));
    assertEquals("failed: broken", failed.error());
    assertTrue(provider.exclusionsSeen.isEmpty());
  }

  @Test
  void stopsAfterMaxAlternativesAndReportsHowManySourcesWereTried() {
    FakeProvider provider = new FakeProvider();
    provider.links.put(LUFTBALLONS, List.of("a", "b", "c", "d"));
    provider.unavailable.addAll(List.of("a", "b", "c", "d"));

    List<DownloadResult> results =
        new AudioFetcher(provider, 2, 2).fetch(List.of(LUFTBALLONS), OUT);

    DownloadResult.DownloadFailed failed =
        assertInstanceOf(DownloadResult.DownloadFailed.class, results.get(0));
    assertEquals(List.of("a", "b", "c"), provider.downloadedLinks);
    assertEquals("unavailable: c (tried 3 sources)", failed.error());
    assertEquals(DownloadResult.Reason.SOURCE_UNAVAILABLE, failed.reason());
  }

  @Test
  void keepsTheOriginalFailureWhenThereIsNoAlternative() {
    FakeProvider provider = new FakeProvider();
    provider.links.put(LUFTBALLONS, List.of("dead"));
    provider.unavailable.add("dead");

    List<DownloadResult> results = new AudioFetcher(provider, 2).fetch(List.of(LUFTBALLONS), OUT);

    DownloadResult.DownloadFailed failed =
        assertInstanceOf(DownloadResult.DownloadFailed.class, results.get(0));
    assertEquals("unavailable: dead", failed.error());
    assertEquals(1, provider.exclusionsSeen.size(), "asked once, got no alternative, stopped");
  }

  @Test
  void keepsResultsInTrackOrderAndLeavesWorkingTracksUntouched() {
    FakeProvider provider = new FakeProvider();
    provider.links.put(LUFTBALLONS, List.of("dead", "alive"));
    provider.links.put(AFRICA, List.of("africa-1"));
    provider.unavailable.add("dead");

    List<DownloadResult> results =
        new AudioFetcher(provider, 2).fetch(List.of(LUFTBALLONS, AFRICA), OUT);

    assertEquals(LUFTBALLONS, results.get(0).resolution().track());
    assertEquals(AFRICA, results.get(1).resolution().track());
    assertInstanceOf(DownloadResult.Downloaded.class, results.get(0));
    DownloadResult.Downloaded africa =
        assertInstanceOf(DownloadResult.Downloaded.class, results.get(1));
    assertSame(AFRICA, africa.resolution().track());
  }

  @Test
  void passesUnresolvedTracksThroughWithoutRetrying() {
    FakeProvider provider = new FakeProvider();

    List<DownloadResult> results = new AudioFetcher(provider, 2).fetch(List.of(AFRICA), OUT);

    assertInstanceOf(DownloadResult.DownloadFailed.class, results.get(0));
    assertTrue(provider.exclusionsSeen.isEmpty());
  }

  private static AudioRef ref(String link) {
    return new AudioRef("fake", link);
  }

  /** Each track has a ranked list of links; some links are scripted to fail. */
  private static final class FakeProvider implements AudioProvider {
    final Map<Track, List<String>> links = new HashMap<>();
    final Set<String> unavailable = new HashSet<>();
    final Set<String> otherFailures = new HashSet<>();
    final List<String> downloadedLinks = Collections.synchronizedList(new ArrayList<>());
    final List<Set<AudioRef>> exclusionsSeen = Collections.synchronizedList(new ArrayList<>());

    @Override
    public String name() {
      return "fake";
    }

    @Override
    public TrackResolution resolveOne(Track track) {
      return pick(track, Set.of());
    }

    @Override
    public TrackResolution resolveOne(Track track, Set<AudioRef> excluding) {
      exclusionsSeen.add(excluding);
      return pick(track, excluding);
    }

    private TrackResolution pick(Track track, Set<AudioRef> excluding) {
      for (String link : links.getOrDefault(track, List.of())) {
        if (!excluding.contains(ref(link))) {
          return new TrackResolution.Resolved(track, ref(link));
        }
      }
      return new TrackResolution.Failed(track, "nothing found");
    }

    @Override
    public DownloadResult downloadOne(TrackResolution resolution, Path outputDir) {
      if (!(resolution instanceof TrackResolution.Resolved resolved)) {
        return new DownloadResult.DownloadFailed(resolution, "unresolved");
      }
      String link = resolved.ref().url();
      downloadedLinks.add(link);
      if (unavailable.contains(link)) {
        return new DownloadResult.DownloadFailed(
            resolution, "unavailable: " + link, DownloadResult.Reason.SOURCE_UNAVAILABLE);
      }
      if (otherFailures.contains(link)) {
        return new DownloadResult.DownloadFailed(resolution, "failed: " + link);
      }
      return new DownloadResult.Downloaded(resolution, outputDir.resolve(link + ".mp3"));
    }
  }
}
