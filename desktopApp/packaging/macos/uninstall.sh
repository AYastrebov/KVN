#!/bin/sh
# Removes KVN's root daemon, its directories and, if asked, a user's KVN data.
#
# Paths (shoes 0.9.4):
#   job              com.shoesproxy.daemon
#   plist            /Library/LaunchDaemons/com.shoesproxy.daemon.plist
#   binary           /Library/PrivilegedHelperTools/shoesd
#   socket dir       /var/run/shoesd
#   log dir          /var/log/shoesd
#   revert record    /var/db/shoesd/applied.json
#
# Order: `launchctl bootout` the job, then confirm with `launchctl print`
# that launchd no longer has it; only then run the installed `shoesd
# uninstall`, which removes only the job, the plist and the binary, so this
# script removes the directories. The revert record is KEPT when it exists:
# it is what the daemon would use to put back the routes and DNS of a session
# that never ended cleanly, and deleting it would strand them.
#
# Usage:
#   sudo sh uninstall.sh              ask, then remove (manual mode)
#   sh uninstall.sh --system          the daemon part; must run as root
#   sh uninstall.sh --user-data [--keep-instance-lock]
#                                     the invoking user's KVN data
#
# --keep-instance-lock is for the running app: it holds a lock on
# Application Support/KVN/instance.lock for as long as it runs, and unlinking
# that file would let a second KVN start beside it. With the flag everything in
# that directory except the lock goes; the app removes the lock and the
# directory itself just before it exits. Manual mode has already closed KVN, so
# it removes the whole directory.
#
# Exit codes:
#   0  success
#   1  refused (wrong user or unknown argument)
#   2  a removal step failed
#   3  success, but the revert record was kept: routes or DNS from the last
#      session may not have been restored, and with the daemon gone nothing
#      will restore them. Only --system and manual mode return it; manual mode
#      treats it as success and goes on to the user data and the app.
# Every step is attempted either way, as in shoesd, with two exceptions: while
# launchd still has the job loaded, none of the system files is removed; and
# manual mode stops after a failed system part, offering neither the user data
# nor the app. A failure (2) outranks a kept record (3).
#
# Test hooks: KVN_ROOT prefixes every system path, and the user's home in
# manual mode, and lifts the root requirement; KVN_UID replaces `id -u` in
# manual mode.

set -u

ROOT="${KVN_ROOT-}"
JOB=com.shoesproxy.daemon
PLIST="$ROOT/Library/LaunchDaemons/$JOB.plist"
BINARY="$ROOT/Library/PrivilegedHelperTools/shoesd"
RUN_DIR="$ROOT/var/run/shoesd"
LOG_DIR="$ROOT/var/log/shoesd"
DB_DIR="$ROOT/var/db/shoesd"
RECORD="$DB_DIR/applied.json"
BUNDLE_ID=com.github.kvn.desktopApp
# KVN's saved-servers master key, as KSafe 3.3.0 names it for
# fileName "kvn" + appNamespace "kvn" (DesktopKSafe.kt). Its store file is
# under Application Support/KVN. KSafe's shared default — ~/.eu_anifantakis_ksafe
# and service eu.anifantakis.ksafe.shared — is not KVN's and is left alone.
KEYCHAIN_SERVICE=eu.anifantakis.ksafe.kvn
KEYCHAIN_ACCOUNT=kvn:__ksafe_master__

FAILED=0
# Set when --system kept the revert record; see exit code 3.
RECORD_KEPT=0

# remove <path>...: rm -rf, counting a failure and carrying on.
remove() {
  rm -rf "$@" || {
    echo "Could not remove: $*" >&2
    FAILED=1
  }
}

current_uid() {
  if [ -n "${KVN_UID-}" ]; then echo "$KVN_UID"; else id -u; fi
}

is_root() {
  [ -n "$ROOT" ] || [ "$(current_uid)" = 0 ]
}

# ask <prompt>: asks and reads one answer; EOF or anything but y/Y is No.
ask() {
  printf '%s ' "$1"
  answer=
  read -r answer || answer=
  case "$answer" in
    y | Y) return 0 ;;
    *) return 1 ;;
  esac
}

system_part() {
  # Unload first, and confirm it. `shoesd uninstall` ignores a failed bootout
  # and deletes the plist and binary anyway, which would leave a running
  # helper without its files; so it runs only once the job is gone, when its
  # own bootout is a no-op. Nothing is deleted from under a job launchd still
  # has loaded: a running daemon keeps its socket and its revert record, and
  # the app must not trash itself with it left behind.
  launchctl bootout "system/$JOB" >/dev/null 2>&1
  if launchctl print "system/$JOB" >/dev/null 2>&1; then
    echo "The KVN helper ($JOB) is still loaded and could not be stopped; its files were left in place." >&2
    FAILED=1
    return
  fi
  if [ -x "$BINARY" ]; then
    "$BINARY" uninstall || FAILED=1
  fi
  remove_file "$PLIST"
  remove_file "$BINARY"
  remove "$RUN_DIR" "$LOG_DIR"
  if [ -e "$RECORD" ]; then
    echo "Note: routes or DNS from the last session may not have been restored; see /var/db/shoesd/applied.json"
    RECORD_KEPT=1
  else
    remove "$DB_DIR"
  fi
}

remove_file() {
  rm -f "$1" || {
    echo "Could not remove: $1" >&2
    FAILED=1
  }
}

# user_data_part <keep_lock>: keep_lock 1 leaves the instance lock; see the header.
user_data_part() {
  defaults delete "$BUNDLE_ID" >/dev/null 2>&1
  kvn_dir="$HOME/Library/Application Support/KVN"
  if [ "$1" = 1 ]; then
    if [ -d "$kvn_dir" ] && [ ! -L "$kvn_dir" ]; then
      # Every entry, dotfiles included; the unmatched globs stay literal and
      # are skipped by the existence test.
      for entry in "$kvn_dir"/* "$kvn_dir"/.[!.]* "$kvn_dir"/..?*; do
        [ -e "$entry" ] || [ -L "$entry" ] || continue
        [ "$entry" = "$kvn_dir/instance.lock" ] && continue
        remove "$entry"
      done
    else
      remove "$kvn_dir"
    fi
  else
    remove "$kvn_dir"
  fi
  remove \
    "$HOME/Library/Preferences/$BUNDLE_ID.plist" \
    "$HOME/Library/Saved Application State/$BUNDLE_ID.savedState" \
    "$HOME/Library/Caches/$BUNDLE_ID"
  security delete-generic-password -s "$KEYCHAIN_SERVICE" -a "$KEYCHAIN_ACCOUNT" >/dev/null 2>&1
  status=$?
  # 44 is errSecItemNotFound: there was no item, which is the goal.
  case "$status" in
    0 | 44) ;;
    *)
      echo "Could not delete KVN's Keychain item (security exited $status)" >&2
      FAILED=1
      ;;
  esac
}

ROUTES_WARNING="Routes or DNS settings from the last VPN session may not have been restored. Restarting your Mac clears them."

finish() {
  if [ "$FAILED" -ne 0 ]; then
    echo "Some steps failed; see the messages above." >&2
    exit 2
  fi
  [ "$RECORD_KEPT" -eq 0 ] || exit 3
  exit 0
}

# offer_app <path>: asks, then removes the bundle, if it exists.
offer_app() {
  if [ -e "$1" ] && ask "Delete $1? [y/N]"; then
    remove "$1"
  fi
}

# user_home: prints $SUDO_USER's home directory, from Directory Services
# rather than assumed to be /Users/<name>; nothing when it cannot be found or
# is not an existing absolute directory.
user_home() {
  home=$(dscl . -read "/Users/$SUDO_USER" NFSHomeDirectory 2>/dev/null |
    awk 'found { sub(/^[ \t]+/, ""); print; exit }
         /^NFSHomeDirectory:/ { sub(/^NFSHomeDirectory:[ \t]*/, ""); if ($0 != "") { print; exit }; found = 1 }')
  if [ -z "$home" ]; then
    # Only a plain account name goes near eval.
    case "$SUDO_USER" in
      "" | -* | *[!A-Za-z0-9._-]*) return ;;
    esac
    home=$(eval echo "~$SUDO_USER")
  fi
  case "$home" in
    /*) [ -d "$ROOT$home" ] && echo "$home" ;;
  esac
}

case "${1-}" in
  --system)
    [ $# -eq 1 ] || { echo "Unexpected arguments" >&2; exit 1; }
    is_root || { echo "--system must run as root" >&2; exit 1; }
    system_part
    finish
    ;;
  --user-data)
    keep_lock=0
    if [ $# -eq 2 ] && [ "$2" = --keep-instance-lock ]; then
      keep_lock=1
    elif [ $# -ne 1 ]; then
      echo "Unexpected arguments" >&2
      exit 1
    fi
    if [ -z "$ROOT" ] && [ "$(id -u)" = 0 ]; then
      echo "--user-data must run as the user whose data it removes, not as root" >&2
      exit 1
    fi
    case "${HOME-}" in
      "" | /)
        echo "HOME is unset or the root directory; refusing to remove anything" >&2
        exit 1
        ;;
    esac
    user_data_part "$keep_lock"
    finish
    ;;
  "")
    if ! is_root || [ -z "${SUDO_USER-}" ]; then
      echo "This needs administrator rights." >&2
      echo "Run it with: sudo sh \"$0\"" >&2
      exit 1
    fi
    # Only this user's KVN: as root, a bare pkill would close every account's.
    pkill -x -U "$SUDO_USER" KVN >/dev/null 2>&1
    system_part
    if [ "$FAILED" -ne 0 ]; then
      echo "The KVN helper could not be fully removed, so your data and the app were left in place." >&2
      exit 2
    fi
    if ask "Also delete $SUDO_USER's KVN servers and settings? [y/N]"; then
      sudo -H -u "$SUDO_USER" /bin/sh "$0" --user-data || FAILED=1
    fi
    offer_app "$ROOT/Applications/KVN.app"
    home=$(user_home)
    case "$home" in
      "" | /) ;;
      *) offer_app "$ROOT$home/Applications/KVN.app" ;;
    esac
    echo "Other accounts' KVN data, if any, was left in place."
    [ "$RECORD_KEPT" -eq 0 ] || echo "$ROUTES_WARNING"
    finish
    ;;
  *)
    echo "Unknown argument: $1" >&2
    echo "Usage: sh uninstall.sh [--system | --user-data [--keep-instance-lock]]" >&2
    exit 1
    ;;
esac
