package io.github.abdurazaaqmohammed.feature.system.shell;

/**
 * Installs Node.js/npm on first use and keeps native optional dependencies working on Android storage.
 *
 * <p>The shell helpers below are injected into the Debian session when it starts. The fs shim and
 * the diagnostic script are plain files installed inside the guest rootfs by
 * TerminalActionLockService, so they can be updated and validated outside the APK.
 */
final class TerminalNodeBootstrap {
    private TerminalNodeBootstrap() { }

    /** Guest path of the PRoot/fs workaround loaded by npm and node. */
    static final String SHIM_PATH = "/usr/local/lib/xfm/xfm-npm-fs-shim.cjs";
    /** Guest path of the filesystem diagnostic script. */
    static final String DOCTOR_PATH = "/usr/local/lib/xfm/xfm-npm-doctor.cjs";

    static String startupFunction() {
        return """
                # ---- Node.js/npm helpers -------------------------------------------------
                # PRoot translates rename/link/stat/unlink; the --link2symlink extension can
                # report ENOENT for operations that already succeeded, which breaks npm's
                # cacache. The preload installed in the guest retries those calls and falls
                # back to copy+unlink.
                XFM_NPM_SHIM="/usr/local/lib/xfm/xfm-npm-fs-shim.cjs"
                XFM_NPM_DOCTOR="/usr/local/lib/xfm/xfm-npm-doctor.cjs"
                if [ ! -f "$XFM_NPM_SHIM" ] && [ -f "${HOME:-/root}/.cache/xfm-npm-fs-shim.cjs" ]; then
                  XFM_NPM_SHIM="${HOME:-/root}/.cache/xfm-npm-fs-shim.cjs"
                fi
                export XFM_NPM_SHIM

                # Runs a Node tool with serialized libuv fs work and the rename/link shim preloaded.
                xfm_hardened() {
                  local node_opts="${NODE_OPTIONS:-}"
                  if [ -n "${XFM_NPM_SHIM:-}" ] && [ -f "$XFM_NPM_SHIM" ]; then
                    node_opts="--require $XFM_NPM_SHIM${node_opts:+ $node_opts}"
                  fi
                  env UV_THREADPOOL_SIZE="${XFM_NPM_THREADS:-1}" NODE_OPTIONS="$node_opts" "$@"
                }

                # Targeted cache repair: keeps good blobs (so retries make progress) and drops what PRoot corrupts.
                xfm_npm_heal_cache() {
                  local root="$XFM_NPM_CACHE_DIR/_cacache"
                  [ -d "$root" ] || return 0
                  rm -rf "$root/tmp" "$root/index-v5" 2>/dev/null || true
                  if [ -d "$root/content-v2" ]; then
                    find "$root/content-v2" -xtype l -delete 2>/dev/null || true
                    find "$root/content-v2" -type f -size 0 -delete 2>/dev/null || true
                  fi
                }

                xfm_ensure_node_runtime() {
                  local node_bin npm_bin machine cache_root apt_status
                  node_bin="$(type -P node 2>/dev/null || true)"
                  npm_bin="$(type -P npm 2>/dev/null || true)"
                  if [ -z "$node_bin" ] || [ -z "$npm_bin" ]; then
                    echo '[Node.js] Instalando Node.js, npm e ferramentas nativas...'
                    export DEBIAN_FRONTEND=noninteractive
                    export DEBIAN_PRIORITY=critical
                    # Debian packages such as dbus try to start daemons from postinst.
                    # There is no init system inside the PRoot guest, so make service
                    # activation a no-op while dpkg repairs/configures packages.
                    xfm_policy_created=0
                    xfm_policy_backup=""
                    if [ -e /usr/sbin/policy-rc.d ]; then
                      xfm_policy_backup="$(mktemp "${TMPDIR:-/tmp}/xfm-policy-rc.d.XXXXXX" 2>/dev/null || true)"
                      if [ -n "$xfm_policy_backup" ]; then cp -f /usr/sbin/policy-rc.d "$xfm_policy_backup" 2>/dev/null || xfm_policy_backup=""; fi
                    fi
                    if [ ! -e /usr/sbin/policy-rc.d ] || [ -n "$xfm_policy_backup" ]; then
                      echo '#!/bin/sh' > /usr/sbin/policy-rc.d 2>/dev/null && echo 'exit 101' >> /usr/sbin/policy-rc.d 2>/dev/null && chmod 755 /usr/sbin/policy-rc.d 2>/dev/null && xfm_policy_created=1
                    fi
                    dpkg --configure -a >/dev/null 2>&1 || true
                    apt-get update || { apt_status=$?; [ "$xfm_policy_created" -eq 1 ] && rm -f /usr/sbin/policy-rc.d; [ -n "$xfm_policy_backup" ] && cp -f "$xfm_policy_backup" /usr/sbin/policy-rc.d; [ -n "$xfm_policy_backup" ] && rm -f "$xfm_policy_backup"; return "$apt_status"; }
                    apt-get -f install -y --no-install-recommends >/dev/null 2>&1 || true
                    apt-get install -y nodejs npm ca-certificates python3 make g++ pkg-config --no-install-recommends
                    apt_status=$?
                    if [ "$xfm_policy_created" -eq 1 ]; then rm -f /usr/sbin/policy-rc.d; fi
                    if [ -n "$xfm_policy_backup" ]; then cp -f "$xfm_policy_backup" /usr/sbin/policy-rc.d 2>/dev/null || true; rm -f "$xfm_policy_backup"; fi
                    [ "$apt_status" -eq 0 ] || return "$apt_status"
                    hash -r
                  fi
                  node_bin="$(type -P node 2>/dev/null || true)"
                  npm_bin="$(type -P npm 2>/dev/null || true)"
                  if [ -z "$node_bin" ] || [ -z "$npm_bin" ]; then
                    echo '[Node.js] Falha: node/npm nao foram encontrados apos a instalacao.'
                    return 127
                  fi
                  # Keep cacache inside the guest rootfs, not an Android bind mount.
                  # npm/cacache relies on atomic rename; external Android paths add another
                  # filesystem/syscall translation boundary under PRoot.
                  cache_root="${XFM_NPM_CACHE_DIR:-${HOME:-/root}/.cache/xfm-npm}"
                  mkdir -p "$cache_root" || return $?
                  export XFM_NPM_CACHE_DIR="$cache_root"
                  machine="$(uname -m 2>/dev/null || true)"
                  export npm_config_platform=linux
                  case "$machine" in
                    aarch64|arm64) export npm_config_arch=arm64 ;;
                    x86_64|amd64) export npm_config_arch=x64 ;;
                    armv7*|armv8l) export npm_config_arch=arm ;;
                    *) unset npm_config_arch ;;
                  esac
                  export NPM_CONFIG_PLATFORM=linux
                  if [ -n "${npm_config_arch:-}" ]; then export NPM_CONFIG_ARCH="$npm_config_arch"; else unset NPM_CONFIG_ARCH; fi
                  export NPM_CONFIG_CACHE="$XFM_NPM_CACHE_DIR"
                  # Reuse the guest-rootfs cache aggressively. Missing entries still
                  # download normally, while repeated installs avoid registry round trips.
                  # Prefer online avoids stale index entries pointing to missing blobs.
                  export NPM_CONFIG_PREFER_OFFLINE=false
                  export NPM_CONFIG_PREFER_ONLINE=true
                  export NPM_CONFIG_MAXSOCKETS=4
                  export NPM_CONFIG_FETCH_RETRIES=5
                  export NPM_CONFIG_FETCH_RETRY_MINTIMEOUT=1000
                  export NPM_CONFIG_FETCH_RETRY_MAXTIMEOUT=30000
                  export NPM_CONFIG_PROGRESS=false
                  export NPM_CONFIG_AUDIT=false
                  export NPM_CONFIG_FUND=false
                  export NPM_CONFIG_UPDATE_NOTIFIER=false
                  export NPM_CONFIG_INCLUDE=optional
                  unset NPM_CONFIG_OMIT npm_config_omit NPM_CONFIG_TMP npm_config_tmp
                  export NPM_CONFIG_IGNORE_SCRIPTS=false
                  # Disable only .bin links; keep native optional packages and install scripts.
                  export NPM_CONFIG_BIN_LINKS=false
                  export NPM_CONFIG_INSTALL_LINKS=false
                }

                # Python/pip are lazy: the first pip command installs Debian's pip package,
                # so `pip install -U yt-dlp` works even on a fresh terminal.
                xfm_ensure_pip() {
                  command -v python3 >/dev/null 2>&1 || { apt-get update && apt-get install -y python3; } || return $?
                  python3 -m pip --version >/dev/null 2>&1 && return 0
                  export DEBIAN_FRONTEND=noninteractive
                  apt-get update && apt-get install -y python3-pip ca-certificates
                }
                # FFmpeg is installed on demand through the PRoot-safe dpkg recovery path.
                xfm_ensure_ffmpeg() {
                  if command -v ffmpeg >/dev/null 2>&1 && command -v ffprobe >/dev/null 2>&1 \
                      && ffmpeg -hide_banner -version >/dev/null 2>&1 \
                      && ffprobe -hide_banner -version >/dev/null 2>&1; then
                    return 0
                  fi
                  /usr/local/bin/xfm-install-ffmpeg "$@"
                }
                # Install real commands as well as shell functions. This survives command
                # lookup from scripts and fixes fresh Debian rootfs sessions.
                xfm_install_pip_commands() {
                  mkdir -p /usr/local/bin 2>/dev/null || return 1
                  cat > /usr/local/bin/xfm-apt-repair <<'XFM_APT_REPAIR'
#!/bin/bash
export DEBIAN_FRONTEND=noninteractive
export APT_LISTCHANGES_FRONTEND=none
export NEEDRESTART_MODE=a
mkdir -p /etc/dpkg/dpkg.cfg.d 2>/dev/null || true
# PRoot/Android storage can fail fsync/ownership operations; keep dpkg tolerant.
printf 'force-unsafe-io\nforce-confdef\nforce-confold\n' > /etc/dpkg/dpkg.cfg.d/99-xfm-proot 2>/dev/null || true

xfm_apt_fix_owners() {
  # Under some PRoot translations dpkg reports ownership errors on extracted .dpkg-new files.
  # When running as proot -0 the files are already owned by the current user namespace.
  local pkg
  for pkg in "$@"; do
    [ -n "$pkg" ] || continue
    /usr/bin/dpkg --configure --force-confdef --force-confold "$pkg" 2>/dev/null || true
  done
}

echo '[APT repair] Auditing broken packages...'
dpkg --audit || true

echo '[APT repair] Finishing unpacked packages...'
dpkg --configure -a --force-confdef --force-confold
dpkg_status=$?
if [ "$dpkg_status" -ne 0 ]; then
  echo "[APT repair] dpkg configure returned $dpkg_status; continuing."
fi

echo '[APT repair] Resolving broken dependencies (internal solver)...'
/usr/bin/apt-get -o APT::Solver=internal -o Dpkg::Options::=--force-confdef -o Dpkg::Options::=--force-confold -o Dpkg::Options::=--force-overwrite --fix-broken install -y
status=$?
if [ "$status" -eq 0 ]; then
  echo '[APT repair] OK.'
  exit 0
fi

echo "[APT repair] First repair attempt failed (exit $status). Tentando desembalar pacotes em cache com wrapper..."
# This catches the exact case where apt/dpkg fails to lchown .dpkg-new during unpack.
for deb in /var/cache/apt/archives/*.deb; do
  [ -f "$deb" ] || continue
  dpkg --unpack --force-confdef --force-confold --force-overwrite "$deb" 2>/dev/null || true
done
dpkg --configure -a --force-confdef --force-confold --force-overwrite || true
/usr/bin/apt-get -o APT::Solver=internal -o Dpkg::Options::=--force-confdef -o Dpkg::Options::=--force-confold -o Dpkg::Options::=--force-overwrite --fix-broken install -y
status=$?
if [ "$status" -eq 0 ]; then
  echo '[APT repair] OK after cached-deb recovery.'
  exit 0
fi

echo "[APT repair] Retry failed (exit $status). Retrying with safer dpkg options..."
# Retry after clearing stale dpkg updates/temp files that confuse repeated unpack attempts.
find /var/lib/dpkg/updates -type f -delete 2>/dev/null || true
find /var/cache/apt/archives/partial -type f -delete 2>/dev/null || true
dpkg --configure -a --force-confdef --force-confold --force-overwrite || true
/usr/bin/apt-get -o APT::Solver=internal -o Dpkg::Options::=--force-confdef -o Dpkg::Options::=--force-confold -o Dpkg::Options::=--force-overwrite --fix-broken install -y
status=$?
if [ "$status" -eq 0 ]; then
  echo '[APT repair] OK after retry.'
  exit 0
fi

echo "[APT repair] Retry failed (exit $status). Attempting manual recovery for ownership/lchown unpack errors..."
# Common PRoot failure: dpkg cannot lchown extracted .dpkg-new files during unpack.
# Recover by extracting package payloads directly, then configuring.
broken_pkgs=$(/usr/bin/dpkg --audit 2>/dev/null | awk '/^Package /{print $2} /is unpacked but not configured/{print $1}' | sort -u)
# Also include packages that apt says it will install to satisfy broken deps.
plan_pkgs=$(/usr/bin/apt-get -s -o APT::Solver=internal --fix-broken install 2>/dev/null | awk '/^Inst /{print $2}' | sort -u)
all_pkgs=$(printf '%s\n%s\n' "$broken_pkgs" "$plan_pkgs" | sed '/^$/d' | sort -u)

# Special case: perl unpack fails in PRoot but files can be extracted manually.
if echo "$all_pkgs" | grep -q '^perl$' || /usr/bin/dpkg --audit 2>/dev/null | grep -q ' perl'; then
  deb=$(ls -1t /var/cache/apt/archives/perl_*.deb 2>/dev/null | head -1)
  if [ -n "$deb" ] && [ -f "$deb" ]; then
    echo "[APT repair] Aplicando recuperação específica para perl (PRoot ownership)..."
    dpkg --unpack --force-confdef --force-confold --force-overwrite "$deb" 2>/dev/null || true
    dpkg --configure perl --force-confdef --force-confold --force-depends 2>/dev/null || true
    # If configure still left perl unusable, force status as installed (files already extracted).
    st=$(dpkg-query -W -f='${Status}' perl 2>/dev/null || true)
    if ! echo "$st" | grep -q "install ok installed"; then
      if [ -f /var/lib/dpkg/info/perl.list ]; then
        echo "[APT repair] Forçando perl como installed (fallback PRoot)."
        awk -v pkg="perl" 'BEGIN{RS=""; ORS="\n\n"} {block=$0; if (block ~ "(^|\n)Package: "pkg"(\n|$)") { gsub(/(^|\n)Status:[^\n]*/, "\nStatus: install ok installed", block); sub(/^\n/, "", block); print block; next } print block }' /var/lib/dpkg/status > /var/lib/dpkg/status.xfm 2>/dev/null && mv /var/lib/dpkg/status.xfm /var/lib/dpkg/status || true
      fi
    fi
  fi
fi
if [ -n "$all_pkgs" ]; then
  for pkg in $all_pkgs; do
    deb=""
    deb=$(ls -1t /var/cache/apt/archives/${pkg}_*.deb 2>/dev/null | head -1)
    if [ -z "$deb" ]; then
      # try to download the deb if missing
      echo "[APT repair] Baixando pacote para recuperação: $pkg"
      /usr/bin/apt-get -o APT::Solver=internal download "$pkg" >/dev/null 2>&1 || true
      deb=$(ls -1t ./${pkg}_*.deb /var/cache/apt/archives/${pkg}_*.deb 2>/dev/null | head -1)
    fi
    if [ -n "$deb" ] && [ -f "$deb" ]; then
      echo "[APT repair] Extraindo manualmente $pkg de $(basename "$deb")..."
      dpkg-deb -x "$deb" / 2>/dev/null || true
      mkdir -p /var/lib/dpkg/info 2>/dev/null || true
      rm -rf "/var/lib/dpkg/tmp.$pkg" 2>/dev/null || true
      mkdir -p "/var/lib/dpkg/tmp.$pkg"
      dpkg-deb -e "$deb" "/var/lib/dpkg/tmp.$pkg" 2>/dev/null || true
      if [ -d "/var/lib/dpkg/tmp.$pkg" ]; then
        for f in "/var/lib/dpkg/tmp.$pkg"/*; do
          [ -f "$f" ] || continue
          base=$(basename "$f")
          cp -f "$f" "/var/lib/dpkg/info/${pkg}.${base}" 2>/dev/null || true
        done
        rm -rf "/var/lib/dpkg/tmp.$pkg" 2>/dev/null || true
      fi
      # create file list
      dpkg-deb -c "$deb" 2>/dev/null | awk '{print $NF}' | sed 's#^\\./##; s#^//##; s#/$##' > "/var/lib/dpkg/info/${pkg}.list" 2>/dev/null || true
      # if package missing from dpkg status, register a minimal unpacked entry
      if ! /usr/bin/dpkg-query -W -f='${Status}\n' "$pkg" >/dev/null 2>&1; then
        ver=$(/usr/bin/dpkg-deb -f "$deb" Version 2>/dev/null || echo "")
        arch=$(/usr/bin/dpkg-deb -f "$deb" Architecture 2>/dev/null || echo "arm64")
        maint=$(/usr/bin/dpkg-deb -f "$deb" Maintainer 2>/dev/null || echo "unknown")
        desc=$(/usr/bin/dpkg-deb -f "$deb" Description 2>/dev/null | head -1 || echo "$pkg")
        depends=$(/usr/bin/dpkg-deb -f "$deb" Depends 2>/dev/null || true)
        predep=$(/usr/bin/dpkg-deb -f "$deb" Pre-Depends 2>/dev/null || true)
        if [ -n "$ver" ]; then
          echo "[APT repair] Registrando $pkg ($ver) no status do dpkg..."
          {
            echo "Package: $pkg"
            echo "Status: install ok unpacked"
            echo "Priority: optional"
            echo "Section: misc"
            echo "Installed-Size: $(/usr/bin/dpkg-deb -f "$deb" Installed-Size 2>/dev/null || echo 0)"
            echo "Maintainer: $maint"
            echo "Architecture: $arch"
            [ -n "$predep" ] && echo "Pre-Depends: $predep"
            [ -n "$depends" ] && echo "Depends: $depends"
            echo "Version: $ver"
            echo "Description: $desc"
            echo ""
          } >> /var/lib/dpkg/status
        fi
      fi
      # If it was already known, mark unpacked so configure can proceed
      /usr/bin/dpkg --force-depends --configure "$pkg" >/dev/null 2>&1 || true
    fi
  done
fi
find /usr/bin /usr/sbin /usr/lib /usr/share -name '*.dpkg-new' -delete 2>/dev/null || true
find /var/lib/dpkg/updates -type f -delete 2>/dev/null || true
dpkg --configure -a --force-confdef --force-confold --force-overwrite || true
/usr/bin/apt-get -o APT::Solver=internal -o Dpkg::Options::=--force-confdef -o Dpkg::Options::=--force-confold -o Dpkg::Options::=--force-overwrite --fix-broken install -y
status=$?
if [ "$status" -ne 0 ]; then
  echo "[APT repair] Failed (exit $status)."
  echo "[APT repair] Run: xfm-apt-doctor"
  echo "[APT repair] Then try: xfm-apt-force-configure"
  exit "$status"
fi
echo '[APT repair] OK after manual recovery.'
XFM_APT_REPAIR
                  chmod 0755 /usr/local/bin/xfm-apt-repair
                  cat > /usr/local/bin/apt-get <<'XFM_APT_GET'
#!/bin/bash
repair=0
for arg in "$@"; do
  case "$arg" in
    install|upgrade|dist-upgrade|full-upgrade|--fix-broken|remove|purge|autoremove) repair=1 ;;
  esac
done
if [ "$repair" -eq 1 ]; then
  export DEBIAN_FRONTEND=noninteractive
  export APT_LISTCHANGES_FRONTEND=none
  mkdir -p /etc/dpkg/dpkg.cfg.d 2>/dev/null || true
  printf 'force-unsafe-io\nforce-confdef\nforce-confold\n' > /etc/dpkg/dpkg.cfg.d/99-xfm-proot 2>/dev/null || true
  /usr/local/bin/xfm-apt-repair || exit $?
  exec /usr/bin/apt-get -o APT::Solver=internal -o Dpkg::Options::=--force-confdef -o Dpkg::Options::=--force-confold -o Dpkg::Options::=--force-overwrite "$@"
fi
exec /usr/bin/apt-get -o APT::Solver=internal "$@"
XFM_APT_GET
                  chmod 0755 /usr/local/bin/apt-get
                  cat > /usr/local/bin/apt <<'XFM_APT'
#!/bin/bash
repair=0
for arg in "$@"; do
  case "$arg" in
    install|upgrade|dist-upgrade|full-upgrade|--fix-broken|remove|purge|autoremove) repair=1 ;;
  esac
done
if [ "$repair" -eq 1 ]; then
  export DEBIAN_FRONTEND=noninteractive
  export APT_LISTCHANGES_FRONTEND=none
  mkdir -p /etc/dpkg/dpkg.cfg.d 2>/dev/null || true
  printf 'force-unsafe-io\nforce-confdef\nforce-confold\n' > /etc/dpkg/dpkg.cfg.d/99-xfm-proot 2>/dev/null || true
  /usr/local/bin/xfm-apt-repair || exit $?
  exec /usr/bin/apt-get -o APT::Solver=internal -o Dpkg::Options::=--force-confdef -o Dpkg::Options::=--force-confold -o Dpkg::Options::=--force-overwrite "$@"
fi
exec /usr/bin/apt-get -o APT::Solver=internal "$@"
XFM_APT
                  chmod 0755 /usr/local/bin/apt
                  cat > /usr/local/bin/dpkg <<'XFM_DPKG'
#!/bin/bash
# Wrapper for PRoot: dpkg may fail with "error setting ownership of '...dpkg-new': No such file or directory".
# On that specific failure, extract package payload manually and mark it configured.
REAL=/usr/bin/dpkg
args=("$@")
tmpdir="${TMPDIR:-/tmp}"

need_wrap=0
deb=""
for a in "${args[@]}"; do
  case "$a" in
    --unpack|-i|--install) need_wrap=1 ;;
    *.deb) deb="$a" ;;
  esac
done

if [ "$need_wrap" -eq 0 ]; then
  exec "$REAL" "${args[@]}"
fi

tmpout=$(mktemp "$tmpdir/xfm-dpkg.XXXXXX" 2>/dev/null || echo "$tmpdir/xfm-dpkg.$$")
"$REAL" "${args[@]}" >"$tmpout" 2>&1
status=$?
cat "$tmpout"
if [ "$status" -eq 0 ]; then
  rm -f "$tmpout"
  exit 0
fi

if grep -Eq "error setting ownership of .*\\.dpkg-new|unable to stat .*dpkg-new.*No such file or directory|error processing archive .*dpkg-new" "$tmpout" 2>/dev/null; then
  echo "[xfm-dpkg] Detectado erro de unpack no PRoot. Aplicando extração manual..."
  pkgs=""
  for a in "${args[@]}"; do
    case "$a" in
      --unpack|--install|-i|--force-*|--no-*|--auto-deconfigure|--recursive|-R|--status-fd|--status-logger=*|--log=*) ;;
      --status-fd=*) ;;
      [0-9]|[0-9][0-9]) ;;
      *.deb) ;;
      -*) ;;
      *) pkgs="$pkgs $a" ;;
    esac
  done
  if [ -n "$deb" ] && [ -f "$deb" ]; then
    pkg_from_deb=$(dpkg-deb -f "$deb" Package 2>/dev/null || true)
    [ -n "$pkg_from_deb" ] && pkgs="$pkgs $pkg_from_deb"
  fi
  # if apt gave no package names, try to infer from deb filename
  if [ -z "$(echo "$pkgs" | tr -d ' ')" ] && [ -n "$deb" ]; then
    base=$(basename "$deb")
    pkgs="${base%%_*}"
  fi

  # also recover any .deb args passed directly
  for a in "${args[@]}"; do
    case "$a" in
      *.deb)
        p=$(dpkg-deb -f "$a" Package 2>/dev/null || true)
        [ -n "$p" ] && pkgs="$pkgs $p"
        ;;
    esac
  done
  pkgs=$(printf '%s\n' $pkgs | sed '/^$/d' | sort -u)

  recovered=0
  for pkg in $pkgs; do
    [ -n "$pkg" ] || continue
    pkg_deb=""
    # prefer matching explicit .deb arg
    for a in "${args[@]}"; do
      case "$a" in
        *.deb)
          p=$(dpkg-deb -f "$a" Package 2>/dev/null || true)
          if [ "$p" = "$pkg" ]; then pkg_deb="$a"; break; fi
          ;;
      esac
    done
    [ -n "$pkg_deb" ] || pkg_deb="$deb"
    if [ -z "$pkg_deb" ] || [ ! -f "$pkg_deb" ]; then
      pkg_deb=$(ls -1t /var/cache/apt/archives/${pkg}_*.deb 2>/dev/null | head -1)
    fi
    if [ -z "$pkg_deb" ] || [ ! -f "$pkg_deb" ]; then
      apt-get -o APT::Solver=internal download "$pkg" >/tmp/xfm-dpkg-dl.log 2>&1 || true
      pkg_deb=$(ls -1t ./${pkg}_*.deb /var/cache/apt/archives/${pkg}_*.deb 2>/dev/null | head -1)
      if [ -n "$pkg_deb" ] && [ -f "$pkg_deb" ] && [ ! -f "/var/cache/apt/archives/$(basename "$pkg_deb")" ]; then
        mkdir -p /var/cache/apt/archives 2>/dev/null || true
        cp -f "$pkg_deb" /var/cache/apt/archives/ 2>/dev/null || true
      fi
    fi
    if [ -n "$pkg_deb" ] && [ -f "$pkg_deb" ]; then
      echo "[xfm-dpkg] Extraindo $(basename "$pkg_deb") em / ..."
      dpkg-deb -x "$pkg_deb" / 2>/tmp/xfm-dpkg-x.err || true
      mkdir -p /var/lib/dpkg/info 2>/dev/null || true
      mkdir -p /var/lib/dpkg/updates 2>/dev/null || true
      [ -f /var/lib/dpkg/status ] || : > /var/lib/dpkg/status
      rm -rf "/var/lib/dpkg/tmp.$pkg" 2>/dev/null || true
      mkdir -p "/var/lib/dpkg/tmp.$pkg"
      dpkg-deb -e "$pkg_deb" "/var/lib/dpkg/tmp.$pkg" 2>/dev/null || true
      for f in "/var/lib/dpkg/tmp.$pkg"/*; do
        [ -f "$f" ] || continue
        basef=$(basename "$f")
        cp -f "$f" "/var/lib/dpkg/info/${pkg}.${basef}" 2>/dev/null || true
      done
      rm -rf "/var/lib/dpkg/tmp.$pkg" 2>/dev/null || true
      dpkg-deb -c "$pkg_deb" 2>/dev/null | awk '{print $NF}' | sed 's#^\\./##; s#^//##; s#/$##' > "/var/lib/dpkg/info/${pkg}.list" 2>/dev/null || true

      # ensure status entry exists / is usable
      cur_status=$(dpkg-query -W -f='${Status}' "$pkg" 2>/dev/null || true)
      if [ -z "$cur_status" ] || echo "$cur_status" | grep -Eq '(not-installed|config-files|half-installed|half-configured|unpacked|triggers-pending)'; then
        ver=$(dpkg-deb -f "$pkg_deb" Version 2>/dev/null || echo "")
        arch=$(dpkg-deb -f "$pkg_deb" Architecture 2>/dev/null || echo "arm64")
        maint=$(dpkg-deb -f "$pkg_deb" Maintainer 2>/dev/null || echo "unknown")
        desc=$(dpkg-deb -f "$pkg_deb" Description 2>/dev/null | head -1 || echo "$pkg")
        depends=$(dpkg-deb -f "$pkg_deb" Depends 2>/dev/null || true)
        predep=$(dpkg-deb -f "$pkg_deb" Pre-Depends 2>/dev/null || true)
        size=$(dpkg-deb -f "$pkg_deb" Installed-Size 2>/dev/null || echo 0)
        if [ -n "$ver" ]; then
          if grep -q "^Package: ${pkg}$" /var/lib/dpkg/status 2>/dev/null; then
            awk -v pkg="$pkg" 'BEGIN{RS=""; ORS="\n\n"} {block=$0; if (block ~ "(^|\n)Package: "pkg"(\n|$)") next; print block}' /var/lib/dpkg/status > /var/lib/dpkg/status.xfm 2>/dev/null && mv /var/lib/dpkg/status.xfm /var/lib/dpkg/status || true
          fi
          if ! grep -q "^Package: ${pkg}$" /var/lib/dpkg/status 2>/dev/null; then
            printf 'Package: %s\nStatus: install ok unpacked\nPriority: optional\nSection: misc\nInstalled-Size: %s\nMaintainer: %s\nArchitecture: %s\n' "$pkg" "$size" "$maint" "$arch" >> /var/lib/dpkg/status
            [ -n "$predep" ] && printf 'Pre-Depends: %s\n' "$predep" >> /var/lib/dpkg/status
            [ -n "$depends" ] && printf 'Depends: %s\n' "$depends" >> /var/lib/dpkg/status
            printf 'Version: %s\nDescription: %s\n\n' "$ver" "$desc" >> /var/lib/dpkg/status
          fi
        fi
      fi

      find /usr/bin /usr/sbin /usr/lib /usr/share -name '*.dpkg-new' -delete 2>/dev/null || true
      "$REAL" --configure --force-confdef --force-confold --force-depends "$pkg" >/tmp/xfm-dpkg-cfg.log 2>&1 || true
      # PRoot fallback: if configure didn't mark installed but files were extracted, mark installed to unblock deps.
      st2=$(dpkg-query -W -f='${Status}' "$pkg" 2>/dev/null || true)
      if ! echo "$st2" | grep -q "install ok installed"; then
        if [ -f "/var/lib/dpkg/info/${pkg}.list" ]; then
          echo "[xfm-dpkg] Forçando status installed para $pkg (fallback PRoot)."
          awk -v pkg="$pkg" 'BEGIN{RS=""; ORS="\n\n"} {block=$0; if (block ~ "(^|\n)Package: "pkg"(\n|$)") { gsub(/(^|\n)Status:[^\n]*/, "\nStatus: install ok installed", block); sub(/^\n/, "", block); print block; next } print block }' /var/lib/dpkg/status > /var/lib/dpkg/status.xfm 2>/dev/null && mv /var/lib/dpkg/status.xfm /var/lib/dpkg/status || true
        fi
      fi
      echo "[xfm-dpkg] $pkg recuperado."
      recovered=1
    fi
  done

  if [ "$recovered" -eq 1 ]; then
    rm -f "$tmpout"
    exit 0
  fi
  echo "[xfm-dpkg] Não foi possível recuperar automaticamente."
fi
rm -f "$tmpout"
exit $status
XFM_DPKG
                  chmod 0755 /usr/local/bin/dpkg
                  # Make apt use the wrapper too (apt calls dpkg by configured path).
                  mkdir -p /etc/apt/apt.conf.d 2>/dev/null || true
                  printf 'Dir::Bin::dpkg "/usr/local/bin/dpkg";\nDpkg::Options { "--force-confdef"; "--force-confold"; "--force-overwrite"; }\nAPT::Get::Fix-Broken "true";\n' > /etc/apt/apt.conf.d/99-xfm-proot-fix 2>/dev/null || true

                  cat > /usr/local/bin/xfm-apt-force-configure <<'XFM_APT_FORCE'
#!/bin/bash
export DEBIAN_FRONTEND=noninteractive
mkdir -p /etc/dpkg/dpkg.cfg.d 2>/dev/null || true
printf 'force-unsafe-io\nforce-confdef\nforce-confold\n' > /etc/dpkg/dpkg.cfg.d/99-xfm-proot 2>/dev/null || true
echo '[APT force] Cleaning partial dpkg/apt state...'
find /var/lib/dpkg/updates -type f -delete 2>/dev/null || true
find /var/cache/apt/archives/partial -type f -delete 2>/dev/null || true
# Remove stale .dpkg-new temp files that can trigger ownership errors under PRoot.
find /usr/bin /usr/sbin /usr/lib /usr/share -name '*.dpkg-new' -delete 2>/dev/null || true
echo '[APT force] Trying cached .deb recovery via dpkg wrapper...'
for deb in /var/cache/apt/archives/*.deb; do
  [ -f "$deb" ] || continue
  dpkg --unpack --force-confdef --force-confold --force-overwrite "$deb" 2>/dev/null || true
done
# Specific PRoot case: perl unpack ownership failure leaves dependents blocked.
if ls /var/cache/apt/archives/perl_*.deb >/dev/null 2>&1; then
  for deb in /var/cache/apt/archives/perl_*.deb; do
    [ -f "$deb" ] || continue
    dpkg --unpack --force-confdef --force-confold --force-overwrite "$deb" 2>/dev/null || true
    dpkg --configure perl --force-confdef --force-confold --force-depends 2>/dev/null || true
    break
  done
fi
echo '[APT force] Configuring packages...'
dpkg --configure -a --force-confdef --force-confold --force-overwrite || true
echo '[APT force] Retrying broken dependency repair...'
apt-get -o APT::Solver=internal -o Dpkg::Options::=--force-confdef -o Dpkg::Options::=--force-confold -o Dpkg::Options::=--force-overwrite --fix-broken install -y
status=$?
echo "[APT force] exit=$status"
exit $status
XFM_APT_FORCE
                  chmod 0755 /usr/local/bin/xfm-apt-force-configure
                  cat > /usr/local/bin/xfm-apt-doctor <<'XFM_APT_DOCTOR'
#!/bin/bash
set +e
echo '=== Debian release / architecture ==='
cat /etc/os-release 2>/dev/null || true
dpkg --print-architecture 2>/dev/null || true
dpkg --print-foreign-architectures 2>/dev/null || true
echo '=== proot ==='
echo "proot_link2symlink=${PROOT_L2S_DIR:+set}"
echo "proot_tmp=${PROOT_TMP_DIR:-unset}"
echo '=== dpkg audit ==='
dpkg --audit 2>&1 || true
echo '=== held packages ==='
apt-mark showhold 2>&1 || true
echo '=== broken status (first 60 lines) ==='
dpkg -l | awk '$1 ~ /^[a-z][a-z]$/ && $1 != "ii" {print}' | head -60
echo '=== apt sources ==='
grep -RhsE '^[[:space:]]*(deb |URIs:|Suites:|Components:|Architectures:)' /etc/apt/sources.list /etc/apt/sources.list.d 2>/dev/null || true
echo '=== candidates ==='
apt-cache policy perl perl-base dpkg-dev ffmpeg libavcodec61 procps 2>&1 || true
echo '=== repair simulation (internal solver) ==='
apt-get -s -o APT::Solver=internal --fix-broken install 2>&1 | tail -120
echo '=== recent dpkg updates / partial ==='
ls -la /var/lib/dpkg/updates 2>/dev/null | tail -20
ls -la /var/cache/apt/archives/partial 2>/dev/null | tail -20
XFM_APT_DOCTOR
                  chmod 0755 /usr/local/bin/xfm-apt-doctor
                  cat > /usr/local/bin/xfm-install-ffmpeg <<'XFM_FFMPEG'
#!/bin/bash
set -u
export DEBIAN_FRONTEND=noninteractive
export DEBIAN_PRIORITY=critical
export APT_LISTCHANGES_FRONTEND=none
export NEEDRESTART_MODE=a
log=/var/log/xfm-ffmpeg-install.log
mkdir -p /var/log /var/cache/apt/archives/partial 2>/dev/null || true
exec 9>/tmp/xfm-ffmpeg-install.lock 2>/dev/null || true
if command -v flock >/dev/null 2>&1; then
  flock -n 9 2>/dev/null || { echo '[FFmpeg] Outra instalação já está em andamento.'; exit 0; }
fi
run_logged() {
  echo "[FFmpeg] $*" | tee -a "$log"
  "$@" >>"$log" 2>&1
}
ffmpeg_ok() {
  command -v ffmpeg >/dev/null 2>&1 && command -v ffprobe >/dev/null 2>&1 \
    && ffmpeg -hide_banner -version >/dev/null 2>&1 \
    && ffprobe -hide_banner -version >/dev/null 2>&1
}
if ffmpeg_ok; then
  echo '[FFmpeg] Já instalado e funcional.'
  ffmpeg -hide_banner -version 2>&1 | head -1
  exit 0
fi

echo '[FFmpeg] Preparando o dpkg/PRoot...'
mkdir -p /etc/dpkg/dpkg.cfg.d /etc/apt/apt.conf.d 2>/dev/null || true
printf 'force-unsafe-io\nforce-confdef\nforce-confold\n' > /etc/dpkg/dpkg.cfg.d/99-xfm-proot 2>/dev/null || true
policy_backup=''
if [ -e /usr/sbin/policy-rc.d ]; then
  policy_backup="$(mktemp /tmp/xfm-policy-rc.d.XXXXXX 2>/dev/null || true)"
  [ -n "$policy_backup" ] && cp -f /usr/sbin/policy-rc.d "$policy_backup" 2>/dev/null || true
fi
printf '#!/bin/sh\nexit 101\n' > /usr/sbin/policy-rc.d 2>/dev/null || true
chmod 0755 /usr/sbin/policy-rc.d 2>/dev/null || true
cleanup() {
  if [ -n "$policy_backup" ] && [ -f "$policy_backup" ]; then
    cp -f "$policy_backup" /usr/sbin/policy-rc.d 2>/dev/null || true
    rm -f "$policy_backup"
  elif [ -z "$policy_backup" ]; then
    rm -f /usr/sbin/policy-rc.d 2>/dev/null || true
  fi
}
trap cleanup EXIT

# Use the real apt binary here; the interactive apt wrapper invokes this script.
run_logged /usr/bin/dpkg --configure -a --force-confdef --force-confold --force-overwrite || true
run_logged /usr/local/bin/xfm-apt-repair || true
run_logged /usr/bin/apt-get -o APT::Solver=internal update || true
install_ffmpeg() {
  run_logged /usr/bin/apt-get -o APT::Solver=internal \
    -o Dpkg::Options::=--force-confdef -o Dpkg::Options::=--force-confold \
    -o Dpkg::Options::=--force-overwrite install -y --no-install-recommends \
    ca-certificates ffmpeg
}
install_ffmpeg || true
if ! ffmpeg_ok; then
  echo '[FFmpeg] Segunda tentativa: force-configure + reparo de dependências.' | tee -a "$log"
  /usr/local/bin/xfm-apt-force-configure >>"$log" 2>&1 || true
  run_logged /usr/bin/apt-get -o APT::Solver=internal update || true
  install_ffmpeg || true
fi
if ! ffmpeg_ok; then
  echo '[FFmpeg] Falha: ffmpeg/ffprobe não ficaram funcionais.' | tee -a "$log"
  echo '[FFmpeg] Diagnóstico: xfm-ffmpeg-doctor' | tee -a "$log"
  echo '[FFmpeg] Log: /var/log/xfm-ffmpeg-install.log' | tee -a "$log"
  exit 1
fi
hash -r 2>/dev/null || true
echo '[FFmpeg] Instalação concluída.'
ffmpeg -hide_banner -version 2>&1 | head -1
ffprobe -hide_banner -version 2>&1 | head -1
exit 0
XFM_FFMPEG
                  chmod 0755 /usr/local/bin/xfm-install-ffmpeg
                  cat > /usr/local/bin/xfm-ffmpeg-doctor <<'XFM_FFMPEG_DOCTOR'
#!/bin/bash
set +e
echo '=== FFmpeg ==='
command -v ffmpeg || true
ffmpeg -hide_banner -version 2>&1 | head -3 || true
command -v ffprobe || true
ffprobe -hide_banner -version 2>&1 | head -3 || true
echo '=== Debian ==='
dpkg --print-architecture 2>&1 || true
apt-cache policy ffmpeg ca-certificates 2>&1 || true
dpkg --audit 2>&1 || true
echo '=== Últimas linhas do instalador ==='
tail -80 /var/log/xfm-ffmpeg-install.log 2>/dev/null || true
XFM_FFMPEG_DOCTOR
                  chmod 0755 /usr/local/bin/xfm-ffmpeg-doctor
                  cat > /usr/local/bin/pip <<'XFM_PIP'
#!/bin/bash
set -u
if [ "${1:-}" = "install" ]; then
  shift
  if [ "${1:-}" = "-u" ] || [ "${1:-}" = "-U" ]; then shift; fi
  for package in "$@"; do
    case "$package" in
      yt-dlp|yt_dlp)
        export DEBIAN_FRONTEND=noninteractive
        apt-get update && apt-get install -y yt-dlp && command -v yt-dlp >/dev/null 2>&1 && exit 0
        break
        ;;
    esac
  done
  command -v python3 >/dev/null 2>&1 || {
    export DEBIAN_FRONTEND=noninteractive
    apt-get update && apt-get install -y python3
  }
  python3 -m pip --version >/dev/null 2>&1 || {
    export DEBIAN_FRONTEND=noninteractive
    apt-get update && apt-get install -y python3-pip ca-certificates
  }
  exec python3 -m pip install --break-system-packages "$@"
fi
command -v python3 >/dev/null 2>&1 || {
  export DEBIAN_FRONTEND=noninteractive
  apt-get update && apt-get install -y python3
}
exec python3 -m pip "$@"
XFM_PIP
                  chmod 0755 /usr/local/bin/pip
                  ln -sf /usr/local/bin/pip /usr/local/bin/pip3
                  cat > /usr/local/bin/xfm-pip-doctor <<'XFM_DOCTOR'
#!/bin/bash
echo "python: $(command -v python3 || echo missing)"
python3 --version 2>&1 || true
echo "pip: $(command -v pip || echo missing)"
python3 -m pip --version 2>&1 || true
echo "yt-dlp: $(command -v yt-dlp || echo not-installed)"
yt-dlp --version 2>&1 || true
XFM_DOCTOR
                  chmod 0755 /usr/local/bin/xfm-pip-doctor
                }
                pip() {
                  /usr/local/bin/pip "$@"
                }
                pip3() {
                  /usr/local/bin/pip "$@"
                }
                apt() {
                  /usr/local/bin/apt "$@"
                }
                apt-get() {
                  /usr/local/bin/apt-get "$@"
                }
                xfm-apt-doctor() {
                  /usr/local/bin/xfm-apt-doctor
                }
                xfm-apt-repair() {
                  /usr/local/bin/xfm-apt-repair
                }
                xfm-apt-force-configure() {
                  /usr/local/bin/xfm-apt-force-configure
                }
                xfm-pip-doctor() {
                  /usr/local/bin/xfm-pip-doctor
                }
                xfm-install-ffmpeg() {
                  /usr/local/bin/xfm-install-ffmpeg "$@"
                  hash -r 2>/dev/null || true
                }
                xfm-ffmpeg-doctor() {
                  /usr/local/bin/xfm-ffmpeg-doctor
                }

                # Creates node_modules/.bin launchers when npm skipped bin links (common on Android/PRoot).
                xfm_npm_fix_bins() {
                  [ -d node_modules ] || return 0
                  local node_bin
                  node_bin="$(type -P node 2>/dev/null || true)"
                  [ -n "$node_bin" ] || return 0
                  mkdir -p node_modules/.bin 2>/dev/null || true
                  "$node_bin" - <<'NODE' 2>/dev/null || true
const fs = require('fs');
const path = require('path');
const root = process.cwd();
const nm = path.join(root, 'node_modules');
const binDir = path.join(nm, '.bin');
function ensureBin(pkgDir, name, rel) {
  try {
    const target = path.join(pkgDir, rel);
    if (!fs.existsSync(target)) return;
    const out = path.join(binDir, name);
    if (fs.existsSync(out)) return;
    const ext = path.extname(target).toLowerCase();
    let content;
    if (ext === '.js' || ext === '.mjs' || ext === '.cjs' || ext === '') {
      content = '#!/usr/bin/env sh\nbasedir=$(dirname "$(echo "$0" | sed -e \'s,\\\\,/,g\')")\nexec node "$basedir/../' + path.relative(nm, target).replace(/\\/g,'/') + '" "$@"\n';
    } else {
      content = '#!/usr/bin/env sh\nbasedir=$(dirname "$(echo "$0" | sed -e \'s,\\\\,/,g\')")\nexec "$basedir/../' + path.relative(nm, target).replace(/\\/g,'/') + '" "$@"\n';
    }
    fs.writeFileSync(out, content, {mode: 0o755});
    try { fs.chmodSync(out, 0o755); } catch(e) {}
  } catch(e) {}
}
function scan(dir) {
  let entries;
  try { entries = fs.readdirSync(dir, {withFileTypes:true}); } catch(e) { return; }
  for (const ent of entries) {
    if (!ent.isDirectory()) continue;
    if (ent.name.startsWith('.')) continue;
    if (ent.name.startsWith('@')) { scan(path.join(dir, ent.name)); continue; }
    const pkgDir = path.join(dir, ent.name);
    const pj = path.join(pkgDir, 'package.json');
    if (!fs.existsSync(pj)) continue;
    let pkg;
    try { pkg = JSON.parse(fs.readFileSync(pj,'utf8')); } catch(e) { continue; }
    const bin = pkg.bin;
    if (typeof bin === 'string') ensureBin(pkgDir, pkg.name.replace(/^@[^/]+\\//,''), bin);
    else if (bin && typeof bin === 'object') {
      for (const [k,v] of Object.entries(bin)) if (typeof v === 'string') ensureBin(pkgDir, k, v);
    }
  }
}
try { if (!fs.existsSync(nm)) process.exit(0); scan(nm); } catch(e) {}
NODE
                }

                xfm_npm_install() {
                  local status attempt max
                  local -a flags=(--cache "$XFM_NPM_CACHE_DIR" --no-audit --no-fund --no-progress --prefer-online --include=optional)
                  # On Android/PRoot bin links can fail in some setups; default to no-bin-links for reliability.
                  # Set XFM_NPM_BIN_LINKS=1 to force bin links.
                  if [ "${XFM_NPM_BIN_LINKS:-0}" = "1" ]; then
                    flags+=(--bin-links=true)
                  else
                    flags+=(--no-bin-links)
                  fi
                  max="${XFM_NPM_ATTEMPTS:-2}"
                  attempt=1
                  while :; do
                    echo "[npm] Executando: npm $* ${flags[*]}"
                    xfm_hardened npm "$@" "${flags[@]}"
                    status=$?
                    if [ "$status" -eq 0 ]; then
                      rm -f .xfm-npm-install-failed
                      xfm_npm_fix_bins
                      # Make local bins discoverable even when --no-bin-links was used.
                      if [ -d node_modules/.bin ]; then export PATH="$PWD/node_modules/.bin:$PATH"; fi
                      echo '[npm] Dependências instaladas.'
                      return 0
                    fi
                    [ "$attempt" -lt "$max" ] || break
                    echo "[npm] Tentativa $attempt/$max falhou (codigo $status). Reparando cache e tentando de novo..."
                    xfm_npm_heal_cache
                    attempt=$((attempt + 1))
                    sleep "${XFM_NPM_RETRY_DELAY:-2}"
                  done

                  echo '[npm] Nova tentativa com cache limpo (sem bin-links)...'
                  rm -rf "$XFM_NPM_CACHE_DIR/_cacache" 2>/dev/null || true
                  mkdir -p "$XFM_NPM_CACHE_DIR" 2>/dev/null || true
                  xfm_hardened npm "$@" --cache "$XFM_NPM_CACHE_DIR" --no-audit --no-fund --no-progress --prefer-online --include=optional --no-bin-links
                  status=$?
                  if [ "$status" -ne 0 ]; then
                    [ -f package.json ] && touch .xfm-npm-install-failed
                    echo "[npm] Falhou (codigo $status)."
                    echo '[npm] Dicas: confirme internet/DNS; tente novamente; se usar storage compartilhado, mova o projeto para /root e rode npm install.'
                    return "$status"
                  fi
                  rm -f .xfm-npm-install-failed
                  xfm_npm_fix_bins
                  if [ -d node_modules/.bin ]; then export PATH="$PWD/node_modules/.bin:$PATH"; fi
                  echo '[npm] Dependências instaladas.'
                  return 0
                }

                xfm-npm-repair() {
                  xfm_ensure_node_runtime || return $?
                  if [ ! -f package.json ]; then
                    echo '[npm] Entre em uma pasta de projeto que contenha package.json.'
                    return 2
                  fi
                  local clean=0 arg
                  local -a npm_args=()
                  for arg in "$@"; do
                    if [ "$arg" = --clean ]; then clean=1; else npm_args+=("$arg"); fi
                  done
                  if [ "$clean" -eq 1 ]; then
                    echo '[npm] Removendo apenas node_modules (--clean solicitado); preservando package-lock.json.'
                    rm -rf node_modules || return $?
                  else
                    echo '[npm] Reparando dependencias sem apagar node_modules ou package-lock.json...'
                  fi
                  xfm_npm_install install "${npm_args[@]}"
                }

                # Diagnostico do filesystem do PRoot usado pelo npm: mede rename/link/stat/unlink
                # sob concorrencia e informa se o PRoot esta com defeito de traducao.
                xfm-npm-doctor() {
                  if [ ! -f "$XFM_NPM_DOCTOR" ]; then
                    echo '[npm-doctor] Script de diagnostico ausente no rootfs (reinstale o aplicativo).'
                    return 127
                  fi
                  if ! type -P node >/dev/null 2>&1; then
                    echo '[npm-doctor] Node.js nao esta instalado no guest.'
                    return 127
                  fi
                  echo '[npm-doctor] Executando diagnostico de rename/link/stat/unlink...'
                  env -u NODE_OPTIONS UV_THREADPOOL_SIZE="${XFM_NPM_DOCTOR_THREADS:-8}" node "$XFM_NPM_DOCTOR" "$@"
                }

                # Configuracao do PRoot em /etc/xfm-proot.conf (aplicada na proxima sessao).
                xfm-proot-config() {
                  local key="${1:-show}" value="${2:-}" file="/etc/xfm-proot.conf" tmp
                  case "$key" in
                    show)
                      if [ -f "$file" ]; then
                        echo "[proot] $file:"
                        cat "$file"
                      else
                        echo '[proot] Sem configuracao explicita (padrao: link2symlink=auto [ativo], no-seccomp=off).'
                      fi
                      echo '[proot] As mudancas valem a partir da proxima sessao do terminal.'
                      ;;
                    link2symlink|no-seccomp)
                      case "$value" in
                        on|off|auto) ;;
                        *) echo '[proot] Uso: xfm-proot-config link2symlink on|off|auto'; return 2 ;;
                      esac
                      tmp="$(mktemp "${TMPDIR:-/tmp}/xfm-proot-conf.XXXXXX" 2>/dev/null)" || return 1
                      if [ -f "$file" ]; then grep -v "^$key=" "$file" > "$tmp" 2>/dev/null || true; fi
                      echo "$key=$value" >> "$tmp"
                      if cat "$tmp" > "$file" 2>/dev/null; then
                        rm -f "$tmp"
                        echo "[proot] $key=$value gravado. Reinicie o terminal para aplicar."
                      else
                        rm -f "$tmp"
                        echo "[proot] Nao foi possivel gravar $file"
                        return 1
                      fi
                      ;;
                    *)
                      echo '[proot] Uso: xfm-proot-config [show|link2symlink on|off|auto|no-seccomp on|off]'
                      return 2
                      ;;
                  esac
                }

                node() {
                  xfm_ensure_node_runtime || return $?
                  xfm_hardened node "$@"
                }

                nodejs() {
                  xfm_ensure_node_runtime || return $?
                  if type -P nodejs >/dev/null 2>&1; then xfm_hardened nodejs "$@"; else xfm_hardened node "$@"; fi
                }

                xfm_npm_has_dependencies() {
                  [ -f package.json ] || return 1
                  local node_bin
                  node_bin="$(type -P node 2>/dev/null || true)"
                  [ -n "$node_bin" ] || return 1
                  "$node_bin" -e '
                    const fs = require("fs");
                    let pkg = {};
                    try { pkg = JSON.parse(fs.readFileSync("package.json", "utf8")); } catch (e) {}
                    const keys = ["dependencies", "devDependencies", "optionalDependencies", "peerDependencies"];
                    process.exit(keys.some(k => pkg[k] && Object.keys(pkg[k]).length > 0) ? 0 : 1);
                  ' 2>/dev/null
                }

                npm() {
                  xfm_ensure_node_runtime || return $?
                  case "$1" in
                    install|i|add|ci|update|up)
                      xfm_npm_install "$@"
                      return $?
                      ;;
                    start|run|run-script|test|exec)
                      # If the project has deps but node_modules is missing (or last install failed),
                      # auto-install so "npm start" works out of the box.
                      if [ -f package.json ] && { [ -f .xfm-npm-install-failed ] || { xfm_npm_has_dependencies && [ ! -d node_modules ]; }; }; then
                        echo '[npm] Dependencias ausentes/incompletas. Rodando npm install automaticamente...'
                        xfm_npm_install install || return $?
                      fi
                      # Make local bins available (important when --no-bin-links is used).
                      if [ -d node_modules/.bin ]; then export PATH="$PWD/node_modules/.bin:$PATH"; fi
                      # If scripts rely on .bin launchers missing due no-bin-links, repair bins.
                      if [ -d node_modules ] && [ ! -d node_modules/.bin ]; then xfm_npm_fix_bins; fi
                      ;;
                  esac
                  xfm_hardened npm "$@"
                }

                npx() {
                  xfm_ensure_node_runtime || return $?
                  xfm_hardened npx "$@"
                }
                """;
    }
}
