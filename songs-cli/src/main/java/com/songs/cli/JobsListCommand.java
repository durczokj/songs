package com.songs.cli;

import com.songs.jobs.ConfigFileJobStore;
import com.songs.jobs.SyncJob;
import com.songs.jobs.TargetOptions;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;

@Command(name = "list", description = "List saved sync jobs.", mixinStandardHelpOptions = true)
final class JobsListCommand implements Callable<Integer> {
  @Override
  public Integer call() {
    try {
      new ConfigFileJobStore()
          .list()
          .forEach(
              job ->
                  System.out.printf(
                      "%s\t%s\t%s\t%s%n",
                      job.name(), job.source(), job.target(), describeFormat(job)));
      return 0;
    } catch (Exception e) {
      System.err.println("songs jobs list: " + e.getMessage());
      return 1;
    }
  }

  private static String describeFormat(SyncJob job) {
    return job.targetOptions() instanceof TargetOptions.Local local
        ? local.downloadFormat().ytDlpName()
        : "-";
  }
}
