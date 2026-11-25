#!/bin/sh
# Smoke test for dist/overlay-pin.jar: argument handling, exit codes, and a real request/answer over a
# Unix-domain socket against ci/fake_plugin.py. Needs java and python3. Run from anywhere:
#   ci/smoke.sh [path/to/overlay-pin.jar]
set -eu
cd "$(dirname "$0")/.."
JAR=${1:-dist/overlay-pin.jar}
tmp=$(mktemp -d)
srv=
cleanup() {
  [ -n "$srv" ] && kill "$srv" 2>/dev/null || true
  rm -rf "$tmp"
}
trap cleanup EXIT INT TERM

pin() { java -jar "$JAR" "$@"; }

fail() {
  echo "FAIL: $*" >&2
  [ -f "$tmp/out" ] && sed 's/^/  | /' "$tmp/out" >&2
  exit 1
}

# expect_exit <code> <args...>: run the CLI, check its exit code, keep its output in $tmp/out
expect_exit() {
  want=$1
  shift
  set +e
  pin "$@" >"$tmp/out" 2>&1
  got=$?
  set -e
  [ "$got" = "$want" ] || fail "overlay-pin $* exited $got, expected $want"
}

expect_out() {
  grep -qF -- "$1" "$tmp/out" || fail "output does not contain: $1"
}

echo "== java"
java -version 2>&1 | head -1

echo "== arguments"
expect_exit 0 --version
expect_out "overlay-pin "
expect_exit 0 --help
expect_out "usage: overlay-pin"
expect_exit 2
expect_out "no command given"
expect_exit 2 pin friends
expect_out 'unknown window "friends"'
expect_exit 2 toggle all
expect_exit 2 --timeout 0 list
# both spellings of --timeout are checked the same way
for t in 0 -5 NaN Infinity abc ""; do
  expect_exit 2 "--timeout=$t" list
  expect_out "--timeout"
done

echo "== plugin not running"
expect_exit 3 --socket "$tmp/none.sock" list
expect_out "no plugin socket"

echo "== round trip over a Unix-domain socket"
sock="$tmp/p.sock"
python3 -I ci/fake_plugin.py "$sock" "$tmp/requests.log" &
srv=$!
i=0
until [ -S "$sock" ]; do
  i=$((i + 1))
  [ "$i" -le 100 ] || fail "fake plugin did not start"
  sleep 0.1
done

expect_exit 0 --socket "$sock" list
expect_out "overlay closed, game 1091500"
expect_out "notes        pinned"
expect_out "browser      not pinned"

expect_exit 0 --socket "$sock" pin BROWSER --no-refresh
expect_out "browser      pinned"
expect_out "the change shows the next time it closes: --no-refresh"

expect_exit 0 --socket "$sock" unpin all
expect_out "flashed it open and shut"

expect_exit 1 --socket "$sock" pin timer
expect_out "no timer window is open"

expect_exit 0 --socket "$sock" status --json
expect_out '"started":true'

# the OVERLAY_AUTOPIN_SOCKET override, as the plugin reads it too
set +e
OVERLAY_AUTOPIN_SOCKET="$sock" java -jar "$JAR" status >"$tmp/out" 2>&1
got=$?
set -e
[ "$got" = 0 ] || fail "OVERLAY_AUTOPIN_SOCKET override exited $got"
expect_out "plugin    running"

cat >"$tmp/expected.log" <<'EOF'
{"cmd":"list"}
{"cmd":"pin","window":"browser","refresh":false}
{"cmd":"unpin","window":"all"}
{"cmd":"pin","window":"timer"}
{"cmd":"status"}
{"cmd":"status"}
EOF

# Linux: the default path is $XDG_RUNTIME_DIR/overlay-autopin.sock. (On macOS the default path under a temp HOME
# would be longer than the 104-byte socket path limit, so it is not checked there.)
if [ "$(uname -s)" = Linux ]; then
  echo "== Linux default socket path"
  mkdir "$tmp/xdg"
  ln -s "$sock" "$tmp/xdg/overlay-autopin.sock"
  set +e
  env -u OVERLAY_AUTOPIN_SOCKET XDG_RUNTIME_DIR="$tmp/xdg" java -jar "$JAR" list >"$tmp/out" 2>&1
  got=$?
  set -e
  [ "$got" = 0 ] || fail "default path via XDG_RUNTIME_DIR exited $got"
  expect_out "notes        pinned"
  echo '{"cmd":"list"}' >>"$tmp/expected.log"
fi
diff -u "$tmp/expected.log" "$tmp/requests.log" >"$tmp/out" 2>&1 || fail "the plugin received different requests"

echo "smoke test passed"
