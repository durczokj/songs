package com.songs.cli;

import com.songs.jobs.ConfigFileJobStore;
import com.songs.jobs.JobStore;
import com.songs.jobs.SyncJob;
import com.songs.repository.PlaylistRepositoryRegistry;
import com.songs.repository.PlaylistWriter;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

@Command(
    name = "create",
    description = "Create or update a saved sync job.",
    mixinStandardHelpOptions = true)
final class JobsCreateCommand implements Callable<Integer> {
  @Parameters(index = "0", description = "Job name")
  String name;

  @Parameters(index = "1", description = "Source playlist URI")
  String sourceUri;

  @Parameters(index = "2", description = "Target playlist URI")
  String targetUri;

  @Option(names = "--force", description = "Replace an existing job.")
  boolean force;

  @Mixin LocalTargetOptionsMixin targetOptions;

  @Override
  public Integer call() {
    try {
      PlaylistRepositoryRegistry registry = RepositoryFactory.create(1);
      registry.readerFor(sourceUri);
      PlaylistWriter writer = registry.writerFor(targetUri);
      SyncJob job = new SyncJob(name, sourceUri, targetUri, targetOptions.resolveFor(writer));
      JobStore store = new ConfigFileJobStore();
      if (!force && store.load(name).isPresent()) {
        System.err.println("songs jobs create: job already exists: " + name);
        return 3;
      }
      store.save(job);
      System.out.println("Created job " + name);
      return 0;
    } catch (Exception e) {
      System.err.println("songs jobs create: " + e.getMessage());
      return 2;
    }
  }
}
