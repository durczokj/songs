package com.songs.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class MediaFormatTest {
  @Test
  void parsesConfigValuesCaseInsensitively() {
    assertEquals(MediaFormat.M4A, MediaFormat.fromValue("m4a"));
    assertEquals(MediaFormat.MP3, MediaFormat.fromValue("MP3"));
  }

  @Test
  void rejectsUnsupportedValues() {
    assertThrows(IllegalArgumentException.class, () -> MediaFormat.fromValue("mp4"));
  }

  @Test
  void carriesTheMatchingFileExtension() {
    assertEquals(".m4a", MediaFormat.M4A.extension());
    assertEquals(".mp3", MediaFormat.MP3.extension());
  }
}
