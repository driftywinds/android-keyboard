# FUTO Keyboard fork

A fork of [futo-org/android-keyboard](https://github.com/futo-org/android-keyboard) (branch `master`) that adds features as an **overlay**: tracked upstream files stay byte-for-byte identical to upstream, so every upstream merge is conflict-free.

## The overlay rule

Fork changes go only in files upstream does not have:

| Path | Contents |
| --- | --- |
| `fork/src/` | Fork Kotlin/Java, package `org.futo.inputmethod.fork.*` |
| `fork/res/` | Fork resources, names prefixed `fork_` |
| `fork/res-override/` | Replacements for upstream resources of the same name |
| `fork/AndroidManifest.xml` | Merged over upstream's manifest |
| `fork/hooks.gradle` | The hooks: every splice of fork code into upstream source |
| `fork/init.gradle` | Gradle init script that applies the overlay |
| `.github/workflows/fork-*.yml` | Fork CI |
| `AGENTS.md` | This file |

To check the rule, with `upstream` as a remote for the repo above:

```sh
git fetch upstream && git diff --diff-filter=a --stat $(git merge-base HEAD upstream/master)
```

It must print nothing. Submodule pointers count too: leave them at upstream's commits.

## How the build works

```sh
git submodule update --init --recursive   # some submodules need git-lfs
./gradlew -I fork/init.gradle assembleStableRelease
```

`-I fork/init.gradle` is what makes it the fork; plain `./gradlew` builds unmodified upstream. The init script:

1. copies `java/src` to `build/fork/src` (task `syncForkSources`),
2. applies the hooks to the copy,
3. points the source sets at the copy and at the files in `fork/`,
4. sets the application ID.

Compiler errors therefore name files in `build/fork/src`, which is regenerated on each build. Fix the hook or the `fork/src` file instead.

Requirements: JDK 17+, `python`/`python3` on PATH, and the SDK and NDK versions in `.ci/Dockerfile`. Without an NDK, not even `syncForkSources` runs, because upstream's build script needs one to configure.

## Hooks

A hook replaces a `find` text, which must occur exactly once in its upstream file, with a `replace` text. Keep hooks to a single call into `fork/src`, using fully qualified names so that no import hook is needed. Write each so that the feature being off gives upstream's behaviour. Only `java/src` can be hooked.

Changes other than source need no hook: use `fork/AndroidManifest.xml`, `fork/res-override/`, or `finalizeDsl` in `fork/init.gradle` for build settings.

## Merging upstream

```sh
git fetch upstream && git merge upstream/master
git submodule update --init --recursive
./gradlew -I fork/init.gradle syncForkSources
```

If upstream changed a hooked line, `syncForkSources` fails and lists each broken hook. Read the new upstream code, update that hook's `find` and `replace`, and rerun. A hook can also still apply but no longer have an effect, when upstream adds a new code path around it; after merges touching emoji drawing, check the surfaces listed below.

If `.ci/Dockerfile` or `ndkVersion` changed, update the SDK versions in `fork-release.yml`.

## App identity

The fork installs next to the official app: application ID `com.dw.fkeyboard` (set in `fork/init.gradle`), name "FUTO Keyboard (fork)" and a purple icon. Changing the ID makes a different app: users lose their settings unless they export them first.

The Kotlin namespace is still `org.futo.inputmethod.latin`, so class names keep it. Code that needs the ID must use `BuildConfig.APPLICATION_ID` or `context.packageName`; after an upstream merge, look for new code that hard-codes `org.futo.inputmethod.latin` as the installed package.

## Feature: custom emoji font

Settings → Keyboard → Emoji font. Code in `fork/src/org/futo/inputmethod/fork/emojifont/`. The imported font lives in app-private storage. Fonts such as JoyPixels are licensed to the user: keep font files out of this public repository, CI artifacts and test data.

It builds on upstream's "compat" emoji font (a bundled Noto for emoji the system lacks) by putting the user's font first. Hooked surfaces: emoji panel, skin tone popup, suggestion bar, key labels and hints, key press preview. Other text (clipboard history, search field, host apps) uses the system font.

Things that are easy to break:

- **U+FE0F.** Android draws `❤ U+FE0F` with the system emoji font even when the custom font has ❤, unless that font has a variation sequence table. `EmojiFont.display()` picks a spelling the custom font will draw. Use it for drawing only; text sent to the editor keeps its original spelling.
- **`Paint.hasGlyph` includes system fallback fonts**, so it cannot tell whether the custom font has an emoji. `FontCoverage` reads the font's cmap table for that.
- **Emoji fonts contain digits, ™, ♥ and so on.** `EmojiFont.looksLikeEmoji` keeps those as text on keys.
- **Direct boot.** The keyboard runs before first unlock, when the font file is unreadable. `EmojiFont.current` retries rather than caching that as "no font".

## Fix: slow settings import

Importing a backup inserts personal dictionary words one by one, and each insert notifies upstream's `UserDictionaryObserver`. Upstream reloads every word on the main thread each time, into a `subList` of the previous list, so the cost grows steeply (about 900 words stalls the import). Two hooks debounce the reload and start from a fresh list. Drop them if upstream fixes this.

## Releases

`.github/workflows/fork-release.yml` builds and signs the `stable` flavor. Run it manually, or push a tag starting with `fork-` to also publish a GitHub release. The header of the file lists the four secrets it needs.

Updates must be signed with the same keystore. If it is lost, users have to uninstall to update.
