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
#   sh uninstall.sh --user-data       the invoking user's KVN data
#
# Exit codes: 0 success; 1 refused (wrong user or unknown argument); 2 a
# removal step failed. Every step is attempted either way, as in shoesd, with
# two exceptions: while launchd still has the job loaded, none of the system
# files is removed; and manual mode stops after a failed system part, offering
# neither the user data nor the app.
#
# Test hooks: KVN_ROOT prefixes every system path and lifts the root
# requirement; KVN_UID replaces `id -u` in manual mode.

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

user_data_part() {
  defaults delete "$BUNDLE_ID" >/dev/null 2>&1
  remove \
    "$HOME/Library/Application Support/KVN" \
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

finish() {
  if [ "$FAILED" -ne 0 ]; then
    echo "Some steps failed; see the messages above." >&2
    exit 2
  fi
  exit 0
}

case "${1-}" in
  --system)
    [ $# -eq 1 ] || { echo "Unexpected arguments" >&2; exit 1; }
    is_root || { echo "--system must run as root" >&2; exit 1; }
    system_part
    finish
    ;;
  --user-data)
    [ $# -eq 1 ] || { echo "Unexpected arguments" >&2; exit 1; }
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
    user_data_part
    finish
    ;;
  "")
    if ! is_root || [ -z "${SUDO_USER-}" ]; then
      echo "This needs administrator rights." >&2
      echo "Run it with: sudo sh \"$0\"" >&2
      exit 1
    fi
    pkill -x KVN >/dev/null 2>&1
    system_part
    if [ "$FAILED" -ne 0 ]; then
      echo "The KVN helper could not be fully removed, so your data and the app were left in place." >&2
      exit 2
    fi
    if ask "Also delete $SUDO_USER's KVN servers and settings? [y/N]"; then
      sudo -H -u "$SUDO_USER" /bin/sh "$0" --user-data || FAILED=1
    fi
    for app in "$ROOT/Applications/KVN.app" "$ROOT/Users/$SUDO_USER/Applications/KVN.app"; do
      if [ -e "$app" ] && ask "Delete $app? [y/N]"; then
        remove "$app"
      fi
    done
    echo "Other accounts' KVN data, if any, was left in place."
    finish
    ;;
  *)
    echo "Unknown argument: $1" >&2
    echo "Usage: sh uninstall.sh [--system | --user-data]" >&2
    exit 1
    ;;
esac
