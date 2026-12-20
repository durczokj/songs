package com.songs.cli;

import com.songs.jobs.ConfigFileJobStore;
import com.songs.jobs.SyncJob;
import com.songs.jobs.TargetOptions;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

@Command(name = "get", description = "Show a saved sync job.", mixinStandardHelpOptions = true)
final class JobsGetCommand implements Callable<Integer> {
  @Parameters(index = "0", description = "Job name")
  String name;

  @Override
  public Integer call() {
    try {
      SyncJob job = new ConfigFileJobStore().load(name).orElse(null);
      if (job == null) {
        System.err.println("songs jobs get: job not found: " + name);
        return 4;
      }
      System.out.println("name: " + job.name());
      System.out.println("source: " + job.source());
      System.out.println("target: " + job.target());
      if (job.targetOptions() instanceof TargetOptions.Local local) {
        System.out.println("downloadFormat: " + local.downloadFormat().ytDlpName());
      }
      return 0;
    } catch (Exception e) {
      System.err.println("songs jobs get: " + e.getMessage());
      return 1;
    }
  }
}
