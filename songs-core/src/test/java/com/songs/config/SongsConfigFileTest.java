package com.songs.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.songs.jobs.JobSpec;
import com.songs.jobs.TargetOptions;
import com.songs.model.MediaFormat;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SongsConfigFileTest {
  @Test
  void missingFileLoadsEmptyConfig(@TempDir Path tempDir) throws Exception {
    SongsConfig config = new SongsConfigFile(tempDir.resolve("config.json")).load();

    assertTrue(config.jobs().isEmpty());
    assertNull(config.settings().concurrency());
  }

  @Test
  void readsTypedFieldsAndToleratesUnknownOnes(@TempDir Path tempDir) throws Exception {
    Path path = tempDir.resolve("config.json");
    Files.writeString(
        path,
        """
            {
              "settings": { "concurrency": 8, "futureSetting": "ignored" },
              "jobs": {
                "favourite": {
                  "source": "apple://source",
                  "target": "file:///target",
                  "futureJobField": "ignored"
                }
              }
            }
            """);

    SongsConfig config = new SongsConfigFile(path).load();

    assertEquals(8, config.settings().concurrency().intValue());
    assertEquals("apple://source", config.jobs().get("favourite").source());
  }

  @Test
  void savedConfigRoundTrips(@TempDir Path tempDir) throws Exception {
    Path path = tempDir.resolve("config.json");
    SongsConfigFile file = new SongsConfigFile(path);
    Map<String, JobSpec> jobs = new LinkedHashMap<>();
    jobs.put("favourite", new JobSpec("apple://source", "file:///target"));
    SongsConfig config = new SongsConfig(new SongsSettings(8), jobs);

    file.save(config);

    assertEquals(config, file.load());
  }

  @Test
  void targetOptionsRoundTripViaTheKindDiscriminator(@TempDir Path tempDir) throws Exception {
    Path path = tempDir.resolve("config.json");
    SongsConfigFile file = new SongsConfigFile(path);
    Map<String, JobSpec> jobs = new LinkedHashMap<>();
    jobs.put(
        "favourite",
        new JobSpec("apple://source", "file:///target", new TargetOptions.Local(MediaFormat.M4A)));
    SongsConfig config = new SongsConfig(new SongsSettings(8), jobs);

    file.save(config);

    String json = Files.readString(path);
    assertTrue(json.contains("\"kind\""), json);
    assertTrue(json.contains("\"m4a\""), json);
    assertEquals(config, file.load());
  }

  @Test
  void jobWithoutTargetOptionsOmitsThemFromTheFile(@TempDir Path tempDir) throws Exception {
    Path path = tempDir.resolve("config.json");
    SongsConfigFile file = new SongsConfigFile(path);
    Map<String, JobSpec> jobs = new LinkedHashMap<>();
    jobs.put("favourite", new JobSpec("apple://source", "spotify://target"));

    file.save(new SongsConfig(new SongsSettings(4), jobs));

    assertFalse(Files.readString(path).contains("targetOptions"));
    assertNull(file.load().jobs().get("favourite").targetOptions());
  }
}
