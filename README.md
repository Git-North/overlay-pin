# overlay-pin

Pin and unpin Steam's in-game overlay windows from a terminal, a script or a hotkey.

Steam lets you pin some overlay windows (Notes, the web browser, Achievements, …) so they stay on top of the game
after you close the overlay with Shift+Tab. Normally you click the pin icon in each window's title bar while the
overlay is open. `overlay-pin` does that click for you, on demand, even while the overlay is closed:

```console
$ overlay-pin list
overlay closed, game 1091500
  notes        pinned
  browser      not pinned

$ overlay-pin pin browser
browser      pinned
(overlay was closed: flashed it open and shut to apply the change)
```

It is a client for the **Overlay Auto-Pin** Millennium plugin, which does the actual clicking inside Steam.

> **Status:** early. The CLI and the plugin's socket are tested against stand-ins (see [Testing](#testing)),
> but not yet against a real Steam. Linux and Windows have not been tried at all.

## Contents

- [Requirements](#requirements)
- [Install](#install)
- [Usage](#usage)
- [How pinning behaves](#how-pinning-behaves)
- [Scripting and hotkeys](#scripting-and-hotkeys)
- [Troubleshooting](#troubleshooting)
- [How it works](#how-it-works)
- [Development](#development)

## Requirements

| What | Version |
| --- | --- |
| Java | 17 or newer (a JDK to build, a JRE is enough to run) |
| OS | macOS, Linux, or Windows 10 version 1803 or newer (needs Unix-domain sockets) |
| Steam | with [Millennium](https://steambrew.app) installed; a Millennium build with async I/O for Lua plugins (`millennium.yield_readable`) |
| Plugin | **Overlay Auto-Pin** with CLI support: branch `autopin-cli` of `Git-North/steam-overlay-pin` (draft PR #1), file `autopin/dist/dev.local.overlay-autopin.star` |

Check Java with `java -version`. Any distribution works (Temurin, Zulu, Corretto, …).

## Install

### 1. Install the plugin

1. Copy `dev.local.overlay-autopin.star` into Millennium's plugins folder:

   | OS | plugins folder |
   | --- | --- |
   | macOS | `~/Library/Application Support/Millennium/plugins` |
   | Linux | `${XDG_DATA_HOME:-~/.local/share}/millennium/plugins` |
   | Windows | `plugins` inside Millennium's install directory |

2. Enable **Overlay Auto-Pin** under Steam → Millennium → Plugins and accept the reload prompt (or restart Steam).
   The build is unsigned, so Millennium marks it as not trusted.

When it is running, the plugin creates its socket file (see [How it works](#how-it-works)). `overlay-pin status`
then answers instead of exiting with code 3.

### 2. Build the CLI

```sh
git clone git@github.com:Git-North/overlay-pin.git
cd overlay-pin
./build.sh            # Windows: build.cmd
```

This writes `dist/overlay-pin.jar` (about 13 KB, no dependencies).

### 3. Put it on your PATH

**macOS / Linux:** link the launcher script into a folder on your PATH. It follows the link back to the jar.

```sh
ln -s "$PWD/overlay-pin" ~/.local/bin/overlay-pin     # or /usr/local/bin
overlay-pin --version
```

**Windows:** add the repo folder to your `Path` (it contains `overlay-pin.cmd`), or call the jar directly:

```bat
java -jar C:\path\to\overlay-pin\dist\overlay-pin.jar list
```

**Without building:** Java can run the source file directly: `java src/OverlayPin.java list`.

## Usage

```
overlay-pin <command> [options]
```

### Commands

| Command | What it does |
| --- | --- |
| `list` | Shows the pinnable overlay windows that are open and whether each is pinned (alias: `ls`) |
| `pin <window\|all>` | Pins a window to the game. `all` pins every open pinnable window |
| `unpin <window\|all>` | Unpins a window. `all` unpins every one |
| `toggle <window>` | Pins it if it is unpinned, unpins it if it is pinned |
| `status` | Shows the plugin's state: running, overlay open or closed, the current game, recent log lines |

Window names are not case-sensitive.

### Windows

| Name | Steam overlay window |
| --- | --- |
| `notes` | Notes |
| `browser` | Web browser |
| `achievements` | Achievements |
| `timer` | Timer |
| `guides` | Guides |
| `discussions` | Discussions |

Friends and other overlay windows cannot be pinned by Steam, so they are not listed.

### Options

| Option | Meaning |
| --- | --- |
| `--no-refresh` | With the overlay closed, don't flash it open and shut. The change then shows the next time you close the overlay |
| `--json` | Print the plugin's raw JSON answer instead of the formatted text |
| `--socket <path>` | Use this socket instead of the default one (also `--socket=<path>`) |
| `--timeout <seconds>` | How long to wait for an answer. Default 10 |
| `-h`, `--help` | Show help |
| `--version` | Show the version |

### Exit codes

| Code | Meaning |
| --- | --- |
| `0` | Done |
| `1` | The plugin answered but reported a failure (window not open, click had no effect, …) |
| `2` | Usage error (unknown command, window or option) |
| `3` | The plugin could not be reached (Steam not running, plugin not enabled, timeout) |

### Examples

```console
$ overlay-pin unpin all
notes        unpinned
browser      already unpinned
(overlay was closed: flashed it open and shut to apply the change)

$ overlay-pin pin browser --no-refresh
browser      pinned
(overlay is closed; the change shows the next time it closes: --no-refresh)

$ overlay-pin toggle notes
notes        pinned

$ overlay-pin status
plugin    running
overlay   closed
game      1091500
auto-pins notes, browser
clicks    2
recent log:
  started; auto-pins: Notes, web browser

$ overlay-pin pin timer
overlay-pin: no timer window is open; open it once in the overlay (Shift+Tab)
$ echo $?
1
```

## How pinning behaves

- **The window has to exist.** Steam only creates an overlay window once you open it in the overlay. Open it
  once with Shift+Tab; after that you can pin and unpin it from the CLI as often as you like. If you close the
  window in the overlay, it is gone again until you reopen it.
- **Overlay open:** the change shows right away, exactly as if you had clicked the pin icon.
- **Overlay closed:** Steam only decides which windows to show over the game at the moment the overlay closes.
  So after the change the plugin opens the overlay from code and closes it again as soon as Steam reports it
  open. In tests that took about 6 ms. Use `--no-refresh` if you'd rather the change wait until your next
  Shift+Tab. Whether a game reacts to that brief open (pausing, losing input) has not been tested yet.
- **The plugin's auto-pin respects you.** Overlay Auto-Pin can pin Notes and the browser automatically. A window
  you pin or unpin with `overlay-pin` is never touched by auto-pin afterwards.
- **Requests run one at a time** inside the plugin. Running several `overlay-pin` commands at once is safe.

## Scripting and hotkeys

Use the exit code to check the result, and `--json` to read details:

```sh
if overlay-pin pin notes; then echo "Notes pinned"; fi

# is the browser pinned? (needs jq)
overlay-pin list --json | jq -r '.windows[] | select(.window == "browser") | .pinned'
```

The JSON answer always has `ok`. On failure it has `error`; `pin`/`unpin`/`toggle` answers have `results`
(`window`, `before`, `pinned`, `changed`) and, when the overlay was closed, `refreshed`.

To bind it to a key, run `overlay-pin toggle browser` from any hotkey tool, for example macOS Shortcuts
("Run Shell Script"), skhd, sxhkd or your desktop's keyboard settings on Linux, or AutoHotkey on Windows. Hotkey
tools often run with a minimal PATH, so use full paths (`/usr/bin/java -jar /path/to/overlay-pin.jar …` or the
full path of the launcher).

## Troubleshooting

**`no plugin socket at …` (exit 3).** The plugin's socket file doesn't exist. Check that Steam is running, that
Overlay Auto-Pin is enabled, and that it is the build with CLI support. The plugin logs
`overlay-autopin: cli socket listening on <path>` when the socket starts, or `cli socket not started: <reason>`
when it can't.

**`cannot connect to …` (exit 3).** The socket file is there but nothing answers. Steam probably quit without
cleaning up; start Steam again. The plugin replaces the stale file when it starts.

**`no answer within 10 s` (exit 3).** The plugin's frontend is busy or not loaded yet (for example right after
Steam starts). Try again, or give it longer with `--timeout 30`.

**`no <window> window is open` (exit 1).** Open that window once in the overlay (Shift+Tab), then retry.

**`clicked the pin button but the pin state did not change` (exit 1).** Steam changed its overlay markup, or
the window is in an unexpected state. Report it with the output of `overlay-pin status`.

**The change happened, but the window doesn't show over the game.** You used `--no-refresh`, or the refresh
failed (the output then says why, for example `no running game known`). Open and close the overlay once.

**Linux with the Flatpak Steam.** The plugin's socket is created inside the Flatpak sandbox, so the default path
may not match. Find the path in the plugin's log line and pass it with `--socket` or `OVERLAY_AUTOPIN_SOCKET`.

**`this Java or OS has no Unix-domain sockets`.** Use Java 17+; on Windows, Windows 10 version 1803 or newer.

**Debugging inside Steam.** In the SharedJSContext devtools console,
`await __overlayAutoPin.command('{"cmd":"list"}')` runs the same request the CLI sends.

## How it works

```
overlay-pin  ──(one JSON line over a Unix-domain socket)──▶  plugin backend (Lua)
                                                                  │ millennium.call_frontend_method
                                                                  ▼
                                                    plugin frontend (Steam's SharedJSContext)
                                                    finds the window, clicks its pin button,
                                                    flashes the overlay if it is closed
```

Socket path (the CLI and the plugin compute the same one):

| OS | Socket |
| --- | --- |
| macOS | `~/Library/Application Support/Millennium/overlay-autopin.sock` |
| Linux | `$XDG_RUNTIME_DIR/overlay-autopin.sock`, else `~/.local/share/millennium/overlay-autopin.sock` |
| Windows | `%LOCALAPPDATA%\Millennium\overlay-autopin.sock` |

`OVERLAY_AUTOPIN_SOCKET` overrides it on both sides; for the plugin it must be set in Steam's environment. On
macOS and Linux the socket file is readable and writable by your user only.

Each connection carries one request line and gets one answer line, for example:

```
→ {"cmd":"pin","window":"notes","refresh":false}
← {"ok":true,"cmd":"pin","overlayOpen":false,"results":[{"window":"notes","before":false,"pinned":true,"changed":true}],"refreshed":false}
```

## Development

```
src/OverlayPin.java          the whole CLI (no dependencies)
build.sh, build.cmd          build dist/overlay-pin.jar
overlay-pin, overlay-pin.cmd launchers
ci/smoke.sh                  smoke test against ci/fake_plugin.py over a real Unix socket
ci/fake_plugin.py            stand-in for the plugin's socket
.github/workflows/build.yml  CI
CLAUDE.md                    notes for working on the code (protocol contract, rules)
```

```sh
./build.sh && ci/smoke.sh    # build and test; the smoke test needs java and python3
```

### Testing

- `ci/smoke.sh`: argument handling, every exit code, and real request/answer round trips over a Unix socket
  against `ci/fake_plugin.py`. It checks the exact request lines the plugin receives, the `OVERLAY_AUTOPIN_SOCKET`
  override, and on Linux the default `$XDG_RUNTIME_DIR` path.
- In the plugin repo, `autopin/tests/cli_socket_test.lua` runs the plugin's real socket code under LuaJIT with this
  CLI as the client (`OVERLAY_PIN_JAR=… npm run test:socket`). `autopin/tests/remote.test.ts` tests the frontend
  side in jsdom.

### CI

`.github/workflows/build.yml` builds with Java 17 and runs the smoke test on a **self-hosted** macOS runner,
because the repo is private and self-hosted runners cost nothing. Register one under Settings → Actions →
Runners; until then runs wait in the queue. An aarch64 Linux job is drafted in comments in the workflow, for a
self-hosted arm64 Linux runner now or `ubuntu-24.04-arm` once the repo is public. Before making the repo public,
move off the self-hosted runner: pull requests from forks could otherwise run code on it.
