package com.songs.model;

import java.nio.file.Path;

public sealed interface DownloadResult
    permits DownloadResult.Downloaded, DownloadResult.DownloadFailed {
  TrackResolution resolution();

  record Downloaded(TrackResolution resolution, Path outputPath) implements DownloadResult {}

  /**
   * {@code error} is for people; {@code reason} is for code deciding what to do next, so callers
   * never have to parse provider-specific error text.
   */
  record DownloadFailed(TrackResolution resolution, String error, Reason reason)
      implements DownloadResult {
    public DownloadFailed {
      reason = reason == null ? Reason.OTHER : reason;
    }

    public DownloadFailed(TrackResolution resolution, String error) {
      this(resolution, error, Reason.OTHER);
    }
  }

  enum Reason {
    /** This link will not play (removed, private, region-blocked); a different link may. */
    SOURCE_UNAVAILABLE,
    /** Anything else. */
    OTHER
  }
}
