package com.songs.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/** Audio container a track is downloaded as. */
public enum MediaFormat {
  MP3("mp3", ".mp3"),
  M4A("m4a", ".m4a");

  private final String ytDlpName;
  private final String extension;

  MediaFormat(String ytDlpName, String extension) {
    this.ytDlpName = ytDlpName;
    this.extension = extension;
  }

  @JsonCreator
  public static MediaFormat fromValue(String value) {
    for (MediaFormat format : values()) {
      if (format.ytDlpName.equalsIgnoreCase(value)) {
        return format;
      }
    }
    throw new IllegalArgumentException("Unsupported media format: " + value);
  }

  @JsonValue
  public String ytDlpName() {
    return ytDlpName;
  }

  public String extension() {
    return extension;
  }
}
