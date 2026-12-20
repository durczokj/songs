package com.songs.cli;

import com.songs.jobs.TargetOptions;
import com.songs.repository.PlaylistWriter;

abstract class TargetOptionsMixin {
  abstract TargetOptions resolveFor(PlaylistWriter writer);
}
