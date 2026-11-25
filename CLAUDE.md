# CLAUDE.md

Guidance for Claude Code (and humans) working in this repository.

## What this is

`overlay-pin` is a small command-line client that pins and unpins Steam's in-game overlay windows. It does no
pinning itself: it sends one JSON request over a Unix-domain socket to the **Overlay Auto-Pin** Millennium plugin
and prints the plugin's JSON answer. The plugin lives in a separate private repo, `Git-North/steam-overlay-pin`
(folder `autopin/`). Its CLI support is on branch `autopin-cli`, draft PR #1.

## Layout

```
src/OverlayPin.java        the whole CLI: argument parsing, socket path, socket exchange, output, a tiny JSON codec
build.sh / build.cmd       javac --release 17 + jar -> dist/overlay-pin.jar (build/ and dist/ are git-ignored)
overlay-pin / .cmd         launchers: java -jar dist/overlay-pin.jar (the shell one resolves symlinks)
ci/smoke.sh                CLI checks against ci/fake_plugin.py over a real Unix socket
ci/fake_plugin.py          canned stand-in for the plugin socket (one JSON line in, one out, per connection)
.github/workflows/build.yml  CI on a self-hosted macOS runner; aarch64 Linux job drafted in comments
```

## Commands

```sh
./build.sh                 # build dist/overlay-pin.jar (needs a JDK 17+)
ci/smoke.sh                # must pass before committing; needs java + python3
java src/OverlayPin.java list   # run from source without building
```

The end-to-end test against the plugin's real Lua socket code lives in the plugin repo:
`cd autopin/tests && OVERLAY_PIN_JAR=<this repo>/dist/overlay-pin.jar LUAJIT=<luajit> npm run test:socket`.
There is no ready LuaJIT on this Mac (the macOS `lupa` wheels leave it out): build one from
`~/.gits/Millennium/thirdparty/forks/luajit/src` with `make`, which gives `src/luajit`.

## Rules

- **One file, no dependencies, Java 17.** Keep `--release 17`. Do not add Maven/Gradle or libraries; the hand-written
  JSON codec is intentional. Unix-domain sockets (`UnixDomainSocketAddress`) need Java 16+, so 17 is the floor.
- **Cross-platform:** macOS, Linux and Windows 10 1803+. No shell-specific behaviour in the Java code; keep
  `build.sh`/`build.cmd` and `overlay-pin`/`overlay-pin.cmd` in step. `.cmd` files are CRLF (see `.gitattributes`).
- **Protocol contract with the plugin.** Change these only together with the plugin:
  - Socket path rule, identical in `defaultSocketPath()` and the plugin's `backend/cli_socket.lua`:
    `$OVERLAY_AUTOPIN_SOCKET`, else macOS `~/Library/Application Support/Millennium/overlay-autopin.sock`,
    Linux `$XDG_RUNTIME_DIR/overlay-autopin.sock` or `~/.local/share/millennium/overlay-autopin.sock`,
    Windows `%LOCALAPPDATA%\Millennium\overlay-autopin.sock`.
  - Request: one line `{"cmd":"list"|"status"|"pin"|"unpin"|"toggle","window":"<name>|all","refresh":false}`.
    Answer: one line, always a JSON object with `ok`; on failure, `error`. See the plugin's `frontend/remote.ts`.
  - Window names: `notes, browser, achievements, timer, guides, discussions` (the `WINDOWS` list here,
    `WINDOW_CLASSES` in the plugin).
- **Exit codes are API** (scripts use them): 0 ok, 1 plugin reported a failure, 2 usage error, 3 plugin not
  reachable. Keep them stable and keep `ci/smoke.sh` checking them.
- When the CLI's output or requests change, update `ci/fake_plugin.py`, `ci/smoke.sh` and the README examples.
- Socket paths must fit `sun_path` (104 bytes on macOS, 108 on Linux): test sockets go in a short
  `mktemp -d` directory, not in long scratch paths.

## CI and GitHub

- The repo is private. CI runs on a **self-hosted** runner on purpose, so it costs nothing. Don't switch jobs to
  GitHub-hosted runners while the repo is private, and don't make the repo public while a self-hosted runner is
  attached (fork PRs could run code on it).
- The user wants zero cost and wants GitHub-changing commands (repo settings, releases, pushes) shown before they
  run. Commit or push only when asked.
- Pushes go over SSH. The `gh` token has no `workflow` scope, so HTTPS pushes that touch `.github/workflows/`
  fail; if SSH times out, it has been a network problem before. Retry, don't work around it.

## Testing with real Steam

Needs Steam with Millennium (a build with `millennium.yield_readable`, upstream commit e5b66db3) and the plugin
build from `autopin-cli`. **Ask the user before restarting Steam**: scripted restarts have crashed Millennium at
startup on this Mac. With the overlay closed, a pin/unpin briefly opens and closes the overlay from code (~6 ms);
whether games notice that is not yet known.
