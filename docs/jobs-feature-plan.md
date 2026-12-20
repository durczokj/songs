# Jobs feature — implementation plan

## Motivation

Today `songs sync <src> <tgt>` re-passes the same URIs on every run. We want to
**name** and **save** a source/target pair as a job, then execute it by name:

```
songs jobs create favourite <src-uri> <tgt-uri>
songs jobs run favourite
```

At the same time the CLI's `SyncCommand` has become heavy: it wires the
repository registry, resolves reader/writer from URIs, constructs a use case,
runs it, and renders — three responsibilities in one class. Introducing a
`SyncJob` abstraction in core lets the CLI shrink to a thin adapter.

## Design decisions (locked in with the user)

1. **Storage**: single JSON config file at `~/.songs/config.json` (override
   with `SONGS_CONFIG=/path/to/file.json`). Top-level keys `settings` and
   `jobs` keep global CLI defaults and named jobs cleanly separated in one
   file. Jackson (already a dep) handles read/write.
2. **`SyncPlaylistUseCase` is deleted** — replaced by `SyncJobRunner`.
3. **`songs sync` is folded into `songs jobs run`**. Ad-hoc invocations pass
   `--source` and `--target`; saved-job invocations pass a name.
4. **Per-job output format** lives in target-scoped options (`targetOptions`),
   not as a flat field on the job — an audio format is meaningless for a future
   Spotify or Apple target. Semantics are **adopt in place**; see below.

## Config file format

```json
{
  "settings": {
    "concurrency": 4
  },
  "jobs": {
    "favourite": {
      "source": "https://music.apple.com/pl/playlist/favourite/pl.u-KVXBDYPFd29j5g",
      "target": "/Users/me/Music/Favourite",
      "targetOptions": { "kind": "local", "downloadFormat": "m4a" }
    },
    "workout": {
      "source": "https://music.apple.com/pl/playlist/workout/pl.u-abc123",
      "target": "/Users/me/Music/Workout"
    }
  }
}
```

- Both top-level keys are optional; missing file → empty config; missing
  `settings` → all defaults; missing `jobs` → no saved jobs.
- Job names are the keys under `jobs`. Names must be non-blank and contain no
  `/` or whitespace.
- `targetOptions` is optional and target-specific. It is omitted for targets
  that have no options; `kind` discriminates the variant.
- Unknown keys inside a job object are preserved on rewrite (forward-compat).
- Unknown keys inside `settings` are preserved but ignored by v1.
- Jackson (already a dependency) does (de)serialization; no new libraries.

## Download format (target options)

A job must be able to produce `mp3` or `m4a`. Format is a property of the
**target adapter**, not of the sync — it is meaningless for a future Spotify or
Apple target — so it lives in a target-scoped options object rather than as a
flat field on the job.

`TargetOptions` follows the existing sealed-interface-with-nested-records idiom
(`DownloadResult`, `TrackResolution`, `AddResult`). Nesting also sidesteps a
constraint: there is no `module-info.java`, so on the classpath a sealed type's
permitted subtypes must live in the same package.

```java
package com.songs.jobs;

@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "kind")
@JsonSubTypes(@JsonSubTypes.Type(value = TargetOptions.Local.class, name = "local"))
public sealed interface TargetOptions permits TargetOptions.Local {

    record Local(MediaFormat downloadFormat) implements TargetOptions {
        public Local {
            downloadFormat = downloadFormat == null ? MediaFormat.MP3 : downloadFormat;
        }
    }
}
```

`MediaFormat` lives in `com.songs.model` so `com.songs.jobs` and
`com.songs.provider.youtube` can share it without depending on each other.

### Semantics: adopt in place

`downloadFormat` governs **new downloads only**. It deliberately does not
describe the folder's existing contents.

- Matching is on title/artist, so an existing `X.m4a` satisfies a source track
  in an `mp3` job and is reported `unchanged`.
- A folder holding a mix of formats is legal, not an error state.
- Nothing is re-encoded and nothing is deleted because of a format change.

The name is the contract: the field never claims the folder is uniform, only
that the next download will be `mp3`.

Rejected:

- **Full override** (delete and re-download off-format files). `plan()` matches
  `Track`, which carries no format, so format cannot participate in planning.
  Forcing it needs a directory purge inside `addTracks`, which makes
  `--dry-run` under-report deletions. Plan fidelity is worth more.
- **Strict error** on a non-conforming folder. `LocalPlaylistRepository.extract`
  serves both the source and the target role (`SyncJobRunner.preview` resolves a
  reader for each), so the check cannot live there without also rejecting a
  mixed-format *source* folder.

Either remains addable later as an `existingFiles` field on
`TargetOptions.Local`, without touching a port.

### Consequence: the local repository becomes format-agnostic

`LocalPlaylistRepository` gains no constructor parameter and never sees
`MediaFormat`. It only stops assuming `.mp3`:

- a `SUPPORTED_EXTENSIONS` constant, with the directory glob widened to
  `*.{mp3,m4a}` (`listMp3Files` becomes `listAudioFiles`);
- `trackFromFilename` strips any supported extension — today it removes exactly
  four characters when the name ends in `.mp3`, so `Queen - X.m4a` would yield
  the title `X.m4a` and silently fail to match, causing a duplicate download;
- `canonicalPath` reuses the downloaded file's real extension instead of
  appending `.mp3`, so the payload is never mislabelled.

The format reaches yt-dlp through `YtDlpConfig`, wired in `RepositoryFactory`.
`PlaylistWriter`, `PlaylistRepositoryRegistry` and `SyncJobRunner` are untouched.

Out of scope: `mp4` video. `yt-dlp -x --audio-format` accepts audio codecs only;
video output would need a different invocation.

## Package layout

### `songs-core`

```
com.songs.config
    SongsSettings               record: concurrency (Optional<Integer>) + raw Map for unknown keys
    SongsConfig                 record: SongsSettings settings + Map<String, SyncJob> jobs
    SongsConfigFile             load/save from ~/.songs/config.json (or SONGS_CONFIG)

com.songs.jobs
    SyncJob                     record(name, source, target, targetOptions) + validation
    JobSpec                     record(source, target, targetOptions) — persisted shape
    TargetOptions               sealed interface; nested record Local(downloadFormat)
    JobStore                    port: save / load / delete / list
    ConfigFileJobStore          adapter over SongsConfigFile (mutates jobs map, saves)
    SyncJobRunner               preview(job) / run(job, dryRun, concurrency)

com.songs.model
    MediaFormat                 enum MP3 | M4A — yt-dlp name + file extension
```

### `songs-cli`

```
com.songs.cli
    SongsCommand                add JobsCommand; drop SyncCommand
    JobsCommand                 parent for the subcommands below
    JobsCreateCommand
    JobsListCommand
    JobsGetCommand
    JobsDeleteCommand
    JobsRunCommand              positional [name] OR --source + --target
    RepositoryFactory           unchanged (still builds the registry)
    Renderer                    unchanged
```

## Core types

### `SyncJob` / `JobSpec`

`JobSpec` is the persisted shape (the job name is the enclosing map key);
`SyncJob` is the same data with its name attached.

```java
public record JobSpec(String source, String target, TargetOptions targetOptions) {}

public record SyncJob(String name, String source, String target, TargetOptions targetOptions) {
    public SyncJob {
        requireNonBlank(name, "name");
        if (name.contains("/") || name.chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException("Invalid job name: " + name);
        }
        requireNonBlank(source, "source");
        requireNonBlank(target, "target");
    }

    public static SyncJob of(String name, JobSpec spec) {
        return new SyncJob(name, spec.source(), spec.target(), spec.targetOptions());
    }

    public JobSpec spec() {
        return new JobSpec(source, target, targetOptions);
    }
}
```

`targetOptions` is nullable: a target with no options omits it, and the mapper's
`Include.NON_NULL` keeps it out of the written JSON.

### `JobStore`

```java
public interface JobStore {
    void save(SyncJob job);
    Optional<SyncJob> load(String name);
    boolean delete(String name);
    List<SyncJob> list();
}
```

### `SyncJobRunner`

Absorbs today's `SyncPlaylistUseCase`. Owns the registry so URI-dispatch stops
leaking into the CLI:

```java
public final class SyncJobRunner {
    private final PlaylistRepositoryRegistry registry;
    private final PlaylistSynchronizer synchronizer;

    public SyncJobRunner(PlaylistRepositoryRegistry registry, PlaylistSynchronizer synchronizer) { ... }

    public SyncPlan preview(SyncJob job) throws IOException {
        return synchronizer.plan(
            registry.readerFor(job.sourceUri()).extract(job.sourceUri()),
            registry.readerFor(job.targetUri()).extract(job.targetUri())
        );
    }

    public SyncResult run(SyncJob job) throws IOException {
        SyncPlan plan = preview(job);
        return synchronizer.apply(plan, registry.writerFor(job.targetUri()));
    }
}
```

### `SongsConfigFile`

- `SongsConfig load()` — parse; missing file → empty config (`new SongsConfig(SongsSettings.empty(), Map.of())`).
- `void save(SongsConfig)` — write pretty-printed JSON atomically (`config.json.tmp` + rename).
- Resolves path from `SONGS_CONFIG` env var, else `~/.songs/config.json`. Creates the parent directory (`~/.songs`) with mode `0700` on first save.
- Preserves unknown keys inside job objects and inside `settings` when saving (round-trip stable).

### `ConfigFileJobStore`

Thin adapter: `save/load/delete/list` translate to `SongsConfig` mutations then
`SongsConfigFile.save`. Settings are untouched.

## CLI commands

### `songs jobs create <name> <source-uri> <target-uri> [--force] [--target-format mp3|m4a]`
- Validates URIs against registry (`registry.readerFor(...)` succeeds for source
  and `registry.writerFor(...)` succeeds for target).
- `--target-format` builds `TargetOptions.Local`; it is a usage error for a target the
  local repository does not handle, rather than a silently stored no-op.
- Fails if `<name>` exists unless `--force`.
- Exit 0 on success, 2 on validation error, 3 on conflict.

### `songs jobs list`
- Prints one line per job: `name\tsource\ttarget`.
- Exit 0.

### `songs jobs get <name>`
- Prints a key/value listing (`name`, `source`, `target`, and `downloadFormat`
  when the job has local target options).
- Exit 0 on success, 4 if not found.

### `songs jobs delete <name>`
- Removes the entry from `jobs`. Exit 0 on success, 4 if not found.

### `songs jobs run [name] [--source URI] [--target URI] [--dry-run] [--concurrency N] [--target-format mp3|m4a]`
- If `name` is given: load the job from the store.
- Else if both `--source` and `--target` are given: build a transient job with
  name `"(inline)"`.
- Else: error, print usage. Exit 2.
- `--concurrency` defaults to `settings.concurrency` if set, else `4`.
- `--target-format` overrides the job's stored `downloadFormat` for this run.
- Delegates to `SyncJobRunner.preview(...)` or `.run(...)`, then `Renderer`.

### Removed
- `SyncCommand` — deleted; behaviour lives in `JobsRunCommand` (`--source/--target`).
- `SyncPlaylistUseCase` — deleted.

## Migration / breaking changes

- `songs sync <src> <tgt>` → `songs jobs run --source <src> --target <tgt>`.
  Bump version to **0.2.0** because this is a breaking CLI change. Document in
  the release notes.
- No file-format migration needed — feature is new.
- `targetOptions` is optional; a job saved without it downloads `mp3`. No
  migration tooling is provided.

## Testing

New tests:
- `SyncJobTest` — validation, `toMap`/`fromMap` round-trip.
- `SongsConfigFileTest` — round-trip through a `@TempDir` file; `SONGS_CONFIG` override; missing file yields empty config; unknown keys in `settings` and inside a job are preserved after save.
- `ConfigFileJobStoreTest` — save/load/delete/list against a `@TempDir` config; verifies `settings` is untouched by job mutations.
- `SyncJobRunnerTest` — preview + run with fake registry, mirroring the deleted `SyncPlaylistUseCase` tests.

CLI tests:
- `JobsCreateCommandTest`, `JobsRunCommandTest` (with `--source/--target` and with a saved job name), `JobsDeleteCommandTest`, `JobsGetCommandTest`, `JobsListCommandTest`.

Download format tests:
- `SongsConfigFileTest` — a job with `TargetOptions.Local` round-trips through
  the `kind` discriminator; a job without `targetOptions` loads as `null`.
- `LocalPlaylistRepositoryTest` — `extract` discovers `.m4a` as well as `.mp3`;
  `trackFromFilename` strips `.m4a` without leaving it in the title; an existing
  `.m4a` makes an `mp3` job report `unchanged` rather than downloading;
  `canonicalPath` preserves the downloaded file's extension.
- `YouTubeAudioProviderTest` — `buildDownloadCommand` emits the configured
  `--audio-format` value.
- `JobsCreateCommandTest` — `--format` is stored; `--format` against a
  non-local target exits 2.

Delete: `SyncPlaylistUseCaseTest` (superseded).

## Implementation plan — download format

Ordered so each step compiles on its own.

1. **`com.songs.model.MediaFormat`** — enum `MP3`, `M4A`, each carrying its
   yt-dlp name and file extension.
2. **`com.songs.jobs.TargetOptions`** — sealed interface with the nested
   `record Local(MediaFormat downloadFormat)`, Jackson `kind` discriminator, and
   `null → MP3` in the compact constructor.
3. **`JobSpec` and `SyncJob`** — add the nullable `targetOptions` field and
   round-trip it through `of()` and `spec()`. `ConfigFileJobStore` is unchanged.
4. **`YtDlpConfig`** — add `MediaFormat format`, defaulted to `MP3` by the
   convenience constructor. In `YouTubeAudioProvider`, extract the argument list
   into a package-private static `buildDownloadCommand` (so the format is
   assertable without shelling out) and replace the literal `"mp3"` with
   `config.format().ytDlpName()`.
5. **`LocalPlaylistRepository`** — make it format-agnostic: add
   `SUPPORTED_EXTENSIONS`, widen the glob to `*.{mp3,m4a}`, strip any supported
   extension in `trackFromFilename`, and have `canonicalPath` reuse the
   downloaded file's extension. No new constructor parameter.
6. **`RepositoryFactory.create(concurrency, targetOptions)`** — resolve the
   options with an exhaustive switch (`case null`, `case TargetOptions.Local`)
   and feed the format into `YtDlpConfig`. Adding a second variant later breaks
   this switch at compile time, which is the point.
7. **CLI** — `--format` on `jobs create` and `jobs run`; print the format in
   `jobs get` and `jobs list`; reject `--format` for a non-local target in
   `jobs create`.
8. **Tests** — as listed under Testing.

Steps 1–2 are additive. Step 5 is a bug fix in its own right: the current
`.mp3`-only glob means any non-mp3 file in a target folder is invisible to
`extract` and therefore both re-downloaded and un-removable.

## Rollout

1. Land core (`config`, `jobs` packages + tests).
2. Land CLI (JobsCommand tree, delete `SyncCommand`).
3. Update `SongsCommand`'s `subcommands` and `version = "songs 0.2.0"`.
4. Update `README` / help text.
5. Release `v0.2.0`; update the Homebrew formula.

## Open questions to confirm before coding

- **`settings` keys** to support in v1 — only `concurrency`, or also `browser_cache`, `log_level`? (Recommended: just `concurrency`; extend later. Unknown keys are preserved either way.)
- **`jobs get`** output — key/value listing or a JSON dump of the job object? (Recommended: key/value; raw JSON is available via `jq '.jobs.favourite' ~/.songs/config.json`.)
- **File permissions** — should we `chmod 600` the config on save (URIs are not secrets, but future keys might be)? (Recommended: yes, defensive default.)
