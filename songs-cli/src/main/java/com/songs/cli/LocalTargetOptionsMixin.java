package com.songs.cli;

import com.songs.jobs.TargetOptions;
import com.songs.model.MediaFormat;
import com.songs.repository.PlaylistReader;
import com.songs.repository.PlaylistWriter;
import picocli.CommandLine.Option;

final class LocalTargetOptionsMixin extends TargetOptionsMixin {
  @Option(
      names = "--target-format",
      description = "Download format for a local target: ${COMPLETION-CANDIDATES}")
  private MediaFormat format;

  @Override
  TargetOptions resolveFor(PlaylistWriter writer) {
    if (format == null) {
      return null;
    }
    if (!(writer instanceof PlaylistReader reader) || !"local".equals(reader.name())) {
      throw new IllegalArgumentException("--target-format only applies to a local target");
    }
    return new TargetOptions.Local(format);
  }

  TargetOptions parsedOptions() {
    return format == null ? null : new TargetOptions.Local(format);
  }
}
