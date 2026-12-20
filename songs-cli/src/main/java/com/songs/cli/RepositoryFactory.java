package com.songs.cli;

import com.songs.http.JdkHttpClient;
import com.songs.jobs.TargetOptions;
import com.songs.matching.ExactTrackMatcher;
import com.songs.provider.youtube.YouTubeAudioProvider;
import com.songs.provider.youtube.YtDlpConfig;
import com.songs.repository.PlaylistRepositoryRegistry;
import com.songs.repository.apple.ApplePlaylistRepository;
import com.songs.repository.local.LocalPlaylistRepository;
import com.songs.repository.local.TagReader;

final class RepositoryFactory {
  private RepositoryFactory() {}

  static PlaylistRepositoryRegistry create(int concurrency) {
    return create(concurrency, null);
  }

  static PlaylistRepositoryRegistry create(int concurrency, TargetOptions targetOptions) {
    // Adding a TargetOptions variant breaks this switch on purpose.
    TargetOptions.Local localOptions =
        switch (targetOptions) {
          case null -> new TargetOptions.Local(null);
          case TargetOptions.Local options -> options;
        };
    JdkHttpClient httpClient = new JdkHttpClient();
    YouTubeAudioProvider audioProvider =
        new YouTubeAudioProvider(httpClient, new YtDlpConfig(localOptions.downloadFormat()));
    LocalPlaylistRepository local =
        new LocalPlaylistRepository(
            audioProvider, new TagReader(), new ExactTrackMatcher(), concurrency);
    return new PlaylistRepositoryRegistry(new ApplePlaylistRepository(), local);
  }
}
