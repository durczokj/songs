package com.songs.jobs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.songs.model.MediaFormat;
import org.junit.jupiter.api.Test;

class SyncJobTest {
  @Test
  void convertsToAndFromTheStoredSpec() {
    SyncJob job = new SyncJob("favourite", "apple://source", "file:///target");

    assertEquals(job, SyncJob.of("favourite", job.spec()));
  }

  @Test
  void carriesTargetOptionsThroughTheStoredSpec() {
    SyncJob job =
        new SyncJob(
            "favourite",
            "apple://source",
            "file:///target",
            new TargetOptions.Local(MediaFormat.M4A));

    assertEquals(job, SyncJob.of("favourite", job.spec()));
    assertEquals(new TargetOptions.Local(MediaFormat.M4A), job.spec().targetOptions());
  }

  @Test
  void rejectsInvalidNamesAndMissingUris() {
    assertThrows(IllegalArgumentException.class, () -> new SyncJob("has space", "a", "b"));
    assertThrows(IllegalArgumentException.class, () -> new SyncJob("nested/name", "a", "b"));
    assertThrows(IllegalArgumentException.class, () -> new SyncJob("job", "", "b"));
    assertThrows(IllegalArgumentException.class, () -> new SyncJob("job", "a", null));
  }
}
