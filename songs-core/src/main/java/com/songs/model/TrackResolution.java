package com.songs.model;

import java.util.ArrayList;
import java.util.List;

public sealed interface TrackResolution permits TrackResolution.Resolved, TrackResolution.Failed {
  Track track();

  /**
   * A track matched to audio. {@code ref} is the best match; {@code alternatives} are lower-ranked
   * matches a provider may fall back to if {@code ref} cannot be downloaded.
   */
  record Resolved(Track track, AudioRef ref, List<AudioRef> alternatives)
      implements TrackResolution {
    public Resolved {
      alternatives = alternatives == null ? List.of() : List.copyOf(alternatives);
    }

    public Resolved(Track track, AudioRef ref) {
      this(track, ref, List.of());
    }

    /** The best match followed by the alternatives, in order of preference. */
    public List<AudioRef> candidates() {
      List<AudioRef> candidates = new ArrayList<>(alternatives.size() + 1);
      candidates.add(ref);
      candidates.addAll(alternatives);
      return List.copyOf(candidates);
    }
  }

  record Failed(Track track, String error) implements TrackResolution {}
}
