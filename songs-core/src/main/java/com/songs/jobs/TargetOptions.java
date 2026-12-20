package com.songs.jobs;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.songs.model.MediaFormat;

/** Target-specific job configuration; meaningless options never reach a target that lacks them. */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "kind")
@JsonSubTypes(@JsonSubTypes.Type(value = TargetOptions.Local.class, name = "local"))
public sealed interface TargetOptions permits TargetOptions.Local {

  /** Options for a {@code file://} target. {@code downloadFormat} governs new downloads only. */
  record Local(MediaFormat downloadFormat) implements TargetOptions {
    public Local {
      downloadFormat = downloadFormat == null ? MediaFormat.MP3 : downloadFormat;
    }
  }
}
