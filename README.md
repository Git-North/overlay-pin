# overlay-pin

Pin and unpin Steam's in-game overlay windows from a terminal. It talks to the
[Overlay Auto-Pin](https://github.com/Git-North/steam-overlay-pin/tree/autopin/autopin) Millennium plugin, which has to be installed and
enabled, in a build with CLI support (its `backend/cli_socket.lua` and `frontend/remote.ts`; not released yet).

```sh
overlay-pin list                 # pinnable windows that are open, and whether they are pinned
overlay-pin pin notes            # pin the Notes window to the game
overlay-pin unpin browser
overlay-pin toggle timer
overlay-pin pin all
overlay-pin status
```

Windows: `notes`, `browser`, `achievements`, `timer`, `guides`, `discussions` (`all` for pin/unpin).

Options: `--no-refresh`, `--json` (print the plugin's raw JSON answer), `--socket <path>`, `--timeout <seconds>`.

Exit codes: `0` ok, `1` the plugin reported a failure, `2` usage error, `3` plugin not reachable.

## What happens

- A window can only be pinned once it exists: open it in the overlay (Shift+Tab) at least once. Closing it there
  removes it again.
- The plugin clicks Steam's own "Pin window to game" button, the same one you would click.
- **Overlay open:** the change shows right away.
- **Overlay closed:** Steam only decides which windows to show over the game when the overlay closes. So after a
  change, the plugin opens the overlay from code and closes it again as soon as Steam reports it open. In tests this
  flash lasted about 6 ms. `--no-refresh` skips it; the change then shows the next time you close the overlay. It
  is not known yet whether a game notices that flash (pause menus, input).
- Auto-pin never undoes a change made here: a window you unpin with the CLI stays unpinned.

## Install

Needs Java 17 or newer (Unix-domain sockets: macOS, Linux, Windows 10 1803+).

```sh
./build.sh          # or build.cmd on Windows: writes dist/overlay-pin.jar
./overlay-pin list  # or overlay-pin.cmd on Windows
```

`overlay-pin` (shell) and `overlay-pin.cmd` (Windows) just run `java -jar dist/overlay-pin.jar`. Put a symlink
to `overlay-pin` on your PATH, or run the jar directly. `java src/OverlayPin.java list` also works without
building.

## How it connects

The plugin's Lua backend (`autopin/backend/cli_socket.lua` in the plugin repo) listens on a Unix-domain socket that only your user can open:

| OS      | socket                                                                              |
| ------- | ----------------------------------------------------------------------------------- |
| macOS   | `~/Library/Application Support/Millennium/overlay-autopin.sock`                     |
| Linux   | `$XDG_RUNTIME_DIR/overlay-autopin.sock`, else `~/.local/share/millennium/overlay-autopin.sock` |
| Windows | `%LOCALAPPDATA%\Millennium\overlay-autopin.sock`                                    |

`OVERLAY_AUTOPIN_SOCKET` overrides it on both sides (for the plugin, it must be set in Steam's environment).
With the Flatpak Steam on Linux, the socket is inside the sandbox; use `--socket` with the path from Steam's log.

Each connection carries one JSON request line, for example `{"cmd":"pin","window":"notes"}`, and gets one JSON
answer line. The backend passes it to the plugin frontend's `remoteCommand`, which runs in Steam's
SharedJSContext. In Steam's devtools console, `__overlayAutoPin.command('{"cmd":"list"}')` does the same.

## CI

`.github/workflows/build.yml` builds the jar with Java 17 and runs `ci/smoke.sh`: argument handling, exit codes,
and a real request/answer over a Unix-domain socket against `ci/fake_plugin.py`. Run it locally with
`./build.sh && ci/smoke.sh`.

It runs on a **self-hosted** macOS runner, because the repo is private (no Actions minutes used). Register one
under Settings → Actions → Runners first, or the job waits in the queue. An aarch64 Linux job is drafted in
comments in the workflow, for a self-hosted arm64 Linux runner now or `ubuntu-24.04-arm` once the repo is public.
Before making the repo public, move off the self-hosted runner: fork pull requests could run code on it.

## Tested

The tests live in the plugin repo, under `autopin/tests/`:

- `tests/remote.test.ts` (jsdom): the frontend side: finding the six window kinds, pin/unpin/toggle/all, the
  overlay refresh and its timeouts, auto-pin respecting CLI changes, bad requests.
- `tests/cli_socket_test.lua` (real LuaJIT, macOS): the backend socket with this CLI and raw clients connecting:
  idle clients, early disconnects, oversized requests, non-ASCII, frontend errors, stop.
- **Not yet tested in real Steam**, and not tested on Linux or Windows at all.
