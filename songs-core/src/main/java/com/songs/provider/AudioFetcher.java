package com.songs.provider;

import com.songs.concurrency.Concurrency;
import com.songs.model.AudioRef;
import com.songs.model.DownloadResult;
import com.songs.model.Track;
import com.songs.model.TrackResolution;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Gets audio for tracks by resolving and then downloading them, and replaces links whose source
 * turns out to be unavailable.
 *
 * <p>Resolving and downloading stay independent: the provider's {@code downloadOne} never searches
 * and {@code resolveOne} never downloads. This class is the only place that connects them, by
 * feeding links that failed to download back into the resolver as exclusions.
 */
public final class AudioFetcher {

  /** Extra resolve-and-download rounds per track after its first link is unavailable. */
  static final int DEFAULT_MAX_ALTERNATIVES = 2;

  private static final Logger logger = LoggerFactory.getLogger(AudioFetcher.class);

  private final AudioProvider provider;
  private final int concurrency;
  private final int maxAlternatives;

  public AudioFetcher(AudioProvider provider, int concurrency) {
    this(provider, concurrency, DEFAULT_MAX_ALTERNATIVES);
  }

  AudioFetcher(AudioProvider provider, int concurrency, int maxAlternatives) {
    this.provider = provider;
    this.concurrency = concurrency;
    this.maxAlternatives = maxAlternatives;
  }

  /** Returns one result per track, in the same order as {@code tracks}. */
  public List<DownloadResult> fetch(List<Track> tracks, Path outputDir) {
    List<TrackResolution> resolutions = provider.resolveMany(tracks, concurrency);
    List<DownloadResult> results =
        new ArrayList<>(provider.downloadMany(resolutions, outputDir, concurrency));

    List<Set<AudioRef>> tried = new ArrayList<>(tracks.size());
    for (TrackResolution resolution : resolutions) {
      Set<AudioRef> refs = new LinkedHashSet<>();
      if (resolution instanceof TrackResolution.Resolved resolved) {
        refs.add(resolved.ref());
      }
      tried.add(refs);
    }

    Set<Integer> noMoreAlternatives = new HashSet<>();
    for (int round = 1; round <= maxAlternatives; round++) {
      List<Integer> unavailable = new ArrayList<>();
      for (int i = 0; i < results.size(); i++) {
        if (isSourceUnavailable(results.get(i)) && !noMoreAlternatives.contains(i)) {
          unavailable.add(i);
        }
      }
      if (unavailable.isEmpty()) {
        break;
      }

      List<TrackResolution> alternatives =
          Concurrency.parallelMap(
              unavailable,
              i -> provider.resolveOne(tracks.get(i), Set.copyOf(tried.get(i))),
              concurrency);

      List<Integer> retrying = new ArrayList<>();
      List<TrackResolution> retryResolutions = new ArrayList<>();
      for (int k = 0; k < unavailable.size(); k++) {
        int i = unavailable.get(k);
        if (alternatives.get(k) instanceof TrackResolution.Resolved alternative) {
          logger.info("Trying another source for {}: {}", tracks.get(i), alternative.ref().url());
          tried.get(i).add(alternative.ref());
          retrying.add(i);
          retryResolutions.add(alternative);
        } else {
          noMoreAlternatives.add(i);
        }
      }

      List<DownloadResult> retried =
          provider.downloadMany(retryResolutions, outputDir, concurrency);
      for (int k = 0; k < retrying.size(); k++) {
        results.set(retrying.get(k), retried.get(k));
      }
    }

    for (int i = 0; i < results.size(); i++) {
      if (results.get(i) instanceof DownloadResult.DownloadFailed failed
          && tried.get(i).size() > 1) {
        results.set(
            i,
            new DownloadResult.DownloadFailed(
                failed.resolution(),
                failed.error() + " (tried " + tried.get(i).size() + " sources)",
                failed.reason()));
      }
    }
    return List.copyOf(results);
  }

  private static boolean isSourceUnavailable(DownloadResult result) {
    return result instanceof DownloadResult.DownloadFailed failed
        && failed.reason() == DownloadResult.Reason.SOURCE_UNAVAILABLE;
  }
}
