package com.songs.provider.youtube;

import com.songs.model.MediaFormat;
import java.time.Duration;

public record YtDlpConfig(
    String binaryPath, String outputTemplate, Duration timeout, MediaFormat format) {

  public YtDlpConfig {
    format = format == null ? MediaFormat.MP3 : format;
  }

  public YtDlpConfig() {
    this(MediaFormat.MP3);
  }

  public YtDlpConfig(MediaFormat format) {
    this("yt-dlp", "%(id)s.%(ext)s", Duration.ofMinutes(5), format);
  }
}
