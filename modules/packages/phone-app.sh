# phone-app — body of the `phone-app` package (modules/packages/phone-app.nix,
# which prepends android_home, java_home, aapt2, sherpa_aar, vad_assets, adb). Not a
# standalone script. Runs Gradle on apps/phone/ of the repo the current
# directory is in: four apps, Pollen (:app, the dictation keyboard), Grove
# (:grove, the voice diary), Prune (:prune, notification-category cleanup) and
# Moss (:moss, the home-screen launcher), and the library they use (:core). Plus
# kb gate (:kb-gate), a throwaway measurement for kb's phone shell, built only
# when named (not in `all`): it needs kb's gate bundle from the private kb input.

# Served by dictation-server's phone profile (preferences.dictation-server.phone).
state=/var/lib/phone-profile

usage() {
  cat >&2 <<EOF
usage: phone-app build [--release | --alpha] [--force] [pollen | grove | prune | moss | moss-lock | kb-gate | all] [-- <gradle args>]
       phone-app test [--force] [-- <gradle args>]
       phone-app install [pollen | grove | prune | moss | moss-lock | kb-gate]
       phone-app publish

  pollen     the default: Pollen (nixconf.phone), APKs under apps/phone/app/build/outputs/apk/
  grove      Grove (nixconf.grove), APKs under apps/phone/grove/build/outputs/apk/
  prune      Prune (nixconf.prune), APKs under apps/phone/prune/build/outputs/apk/
  moss       Moss (nixconf.moss), APKs under apps/phone/moss/build/outputs/apk/
  moss-lock  Moss Lock (nixconf.moss.lock), the double-tap-to-lock companion; install it
             over adb (Play Protect blocks it from a file), signed with Moss's keys
  kb-gate    kb gate (nixconf.kbgate), the phone-shell gate: debug or --alpha only, never in
             \`all\`; its bundle is built from kb's flake (\`nix build .#kb-phone-gate\`)
  all        all five (not kb-gate)
  build      debug APK → …/apk/debug/<app|grove>-debug.apk
  --release  signed with ~/.config/phone-app/release.jks (Pollen), grove-release.jks
             (Grove), prune-release.jks (Prune) or moss-release.jks (Moss) → …/apk/release/<module>-release.apk
  --alpha    "Pollen α" / "Grove α" / "Prune α" / "Moss α" (<id>.alpha, installs next to the real
             app), signed with ~/.config/phone-app/alpha.jks if present (one key for
             all), else the debug key → …/apk/alpha/<module>-alpha.apk (what CI builds)
  test       JVM unit tests and Android lint of every module (app, core, grove, prune, moss, moss-lock)
  install    adb install -r the release APK (else the debug one) to the phone on USB
  publish    copy Pollen's release APK to $state/app/ and point app.json at it
             (Pollen's in-app update picks it up; no redeploy). Grove has no
             in-app updater yet.
  --force    run even on a machine that offloads its builds (/etc/nix/machines)
EOF
  exit 2
}
die() {
  echo "phone-app: $*" >&2
  exit 1
}

[ $# -ge 1 ] || usage
cmd=$1
shift

release=0
alpha=0
force=0
which=pollen
extra=()
while [ $# -gt 0 ]; do
  case "$1" in
    --release) release=1 ;;
    --alpha) alpha=1 ;;
    pollen | grove | prune | moss | moss-lock | kb-gate | all) which=$1 ;;
    --force) force=1 ;;
    --)
      shift
      extra=("$@")
      break
      ;;
    -h | --help) usage ;;
    *) usage ;;
  esac
  shift
done

# The Android SDK, Gradle caches and builds are big: keep them off machines
# whose nix daemon offloads to a builder (hazel).
guard() {
  if [ "$force" = 0 ] && [ -s /etc/nix/machines ]; then
    echo "phone-app: this machine offloads its builds; run on the builder or pass --force" >&2
    exit 2
  fi
}

root=$(git rev-parse --show-toplevel 2>/dev/null) || die "not inside the nixconf repo"
[ -f "$root/apps/phone/settings.gradle.kts" ] || die "$root/apps/phone is not the phone app"
# Gradle module per app; its APK for a build type (debug, release, alpha).
module() {
  case "$1" in
    grove | prune | moss | moss-lock | kb-gate) echo "$1" ;;
    *) echo app ;;
  esac
}
apk() { echo "$root/apps/phone/$(module "$1")/build/outputs/apk/$2/$(module "$1")-$2.apk"; }
apps() { if [ "$which" = all ]; then echo pollen grove prune moss moss-lock; else echo "$which"; fi; }
release_apk=$(apk pollen release)

# Signing inputs, outside git (back them up in the vault: a lost key means
# uninstalling the app, and its drafts, to install a new one).
signing_dir=$HOME/.config/phone-app
keystore=$signing_dir/release.jks
signing_props=$signing_dir/signing.properties
alpha_keystore=$signing_dir/alpha.jks
alpha_props=$signing_dir/alpha.properties
# Grove's release key is its own (apps/phone/grove/tools/grove-signing-keys.sh).
grove_keystore=$signing_dir/grove-release.jks
grove_props=$signing_dir/grove-signing.properties
# Prune's too (none yet: a release build of Prune needs both files).
prune_keystore=$signing_dir/prune-release.jks
prune_props=$signing_dir/prune-signing.properties
# Moss's too (none yet).
moss_keystore=$signing_dir/moss-release.jks
moss_props=$signing_dir/moss-signing.properties

run_gradle() {
  export ANDROID_HOME=$android_home ANDROID_SDK_ROOT=$android_home JAVA_HOME=$java_home
  gradle --project-dir "$root/apps/phone" \
    "-Pandroid.aapt2FromMavenOverride=$aapt2" \
    "-PsherpaAar=$sherpa_aar" \
    "-PvadAssets=$vad_assets" \
    "-PprofileUrl=$profile_url" \
    "${gate_args[@]}" "$@" "${extra[@]}"
}

# Each app has its own version line. Pollen: versionCode = the repo's commit
# count, versionName = short rev (+ -dirty). Grove: versionCode = the count of
# commits touching Grove (its module and :core), versionName = <base in
# grove/build.gradle.kts>.<that count>-<short rev>. Prune: the same, over
# apps/phone/prune and :core; Moss over apps/phone/moss and :core.
version_args() {
  local code name grove_code prune_code moss_code lock_code
  code=$(git -C "$root" rev-list --count HEAD)
  name=$(git -C "$root" rev-parse --short HEAD)
  [ -z "$(git -C "$root" status --porcelain)" ] || name=$name-dirty
  grove_code=$(git -C "$root" rev-list --count HEAD -- apps/phone/grove apps/phone/core)
  prune_code=$(git -C "$root" rev-list --count HEAD -- apps/phone/prune apps/phone/core)
  # +40: Moss's first alphas came from its unsquashed branch (count 40 there), and Android
  # refuses a lower versionCode ("package seems invalid" on HyperOS); keep in step with CI.
  moss_code=$(($(git -C "$root" rev-list --count HEAD -- apps/phone/moss apps/phone/core) + 40))
  lock_code=$(git -C "$root" rev-list --count HEAD -- apps/phone/moss-lock)
  gate_code=$(git -C "$root" rev-list --count HEAD -- apps/phone/kb-gate)
  echo "-PversionCode=$code" "-PversionName=$name" \
    "-PgroveVersionCode=$grove_code" "-PgroveVersionName=$grove_code-$name" \
    "-PpruneVersionCode=$prune_code" "-PpruneVersionName=$prune_code-$name" \
    "-PmossVersionCode=$moss_code" "-PmossVersionName=$moss_code-$name" \
    "-PmossLockVersionCode=$lock_code" "-PmossLockVersionName=$lock_code-$name" \
    "-PkbGateVersionCode=$gate_code" "-PkbGateVersionName=$gate_code-$name"
}

# Gradle tasks: assemble<Type> for each selected app.
tasks() {
  local a
  for a in $(apps); do echo ":$(module "$a"):assemble$1"; done
}

need_signing() {
  local a
  for a in $(apps); do
    case "$a" in
      grove)
        [ -f "$grove_keystore" ] && [ -f "$grove_props" ] && continue
        die "build --release grove needs $grove_keystore and $grove_props: run apps/phone/grove/tools/grove-signing-keys.sh once"
        ;;
      prune)
        [ -f "$prune_keystore" ] && [ -f "$prune_props" ] && continue
        die "build --release prune needs $prune_keystore and $prune_props (as Grove's, with alias prune)"
        ;;
      moss | moss-lock)
        [ -f "$moss_keystore" ] && [ -f "$moss_props" ] && continue
        die "build --release moss needs $moss_keystore and $moss_props (as Grove's, with alias moss)"
        ;;
    esac
  done
  [[ " $(apps) " == *" pollen "* ]] || return 0
  [ -f "$keystore" ] && [ -f "$signing_props" ] && return
  cat >&2 <<EOF
phone-app: build --release needs the release key, kept outside git:
  $keystore
  $signing_props
Create them once (keytool is in the JDK: $java_home/bin/keytool):

  mkdir -p ~/.config/phone-app
  keytool -genkeypair -v -keystore ~/.config/phone-app/release.jks -keyalg RSA -keysize 4096 -validity 36500 -alias nixconf-phone
  printf '%s\n' 'storePassword=<store password>' 'keyAlias=nixconf-phone' 'keyPassword=<key password>' > ~/.config/phone-app/signing.properties
  chmod 600 ~/.config/phone-app/signing.properties

and back both files up in the vault.
EOF
  exit 1
}

# kb gate's bundle (fold, log, vectors, the Desk and Learn pages), built by kb's flake through
# this flake's private kb input; only when kb-gate is being built.
gate_args=()
gate_assets() {
  local out
  out=$(nix build --no-link --print-out-paths "$root#kb-phone-gate") ||
    die "kb's gate bundle did not build (nix build $root#kb-phone-gate): the private kb input needs the owner's GitHub key"
  gate_args=("-PkbGateAssets=$out")
  echo "phone-app: kb gate bundle $out" >&2
}

case "$cmd" in
  build)
    [ "$release" = 0 ] || need_signing
    guard
    if [[ " $(apps) " == *" kb-gate "* ]]; then
      [ "$release" = 0 ] || die "kb-gate has no release build (debug or --alpha)"
      gate_assets
    fi
    # shellcheck disable=SC2046 # several words on purpose
    if [ "$release" = 1 ]; then
      # Gradle configures every module and reads the properties files it is given,
      # so pass only the keys that exist (need_signing checked the selected apps').
      release_signing=()
      if [ -f "$keystore" ] && [ -f "$signing_props" ]; then
        release_signing+=("-PreleaseStoreFile=$keystore" "-PsigningProperties=$signing_props")
      fi
      if [ -f "$grove_keystore" ] && [ -f "$grove_props" ]; then
        release_signing+=("-PgroveReleaseStoreFile=$grove_keystore" "-PgroveSigningProperties=$grove_props")
      fi
      if [ -f "$prune_keystore" ] && [ -f "$prune_props" ]; then
        release_signing+=("-PpruneReleaseStoreFile=$prune_keystore" "-PpruneSigningProperties=$prune_props")
      fi
      if [ -f "$moss_keystore" ] && [ -f "$moss_props" ]; then
        release_signing+=("-PmossReleaseStoreFile=$moss_keystore" "-PmossSigningProperties=$moss_props")
      fi
      run_gradle $(tasks Release) $(version_args) "${release_signing[@]}"
      type=release
    elif [ "$alpha" = 1 ]; then
      alpha_signing=()
      if [ -f "$alpha_keystore" ] && [ -f "$alpha_props" ]; then
        alpha_signing=("-PalphaStoreFile=$alpha_keystore" "-PalphaSigningProperties=$alpha_props")
      fi
      run_gradle $(tasks Alpha) $(version_args) "${alpha_signing[@]}"
      type=alpha
    else
      run_gradle $(tasks Debug) $(version_args)
      type=debug
    fi
    for a in $(apps); do
      [ -f "$(apk "$a" "$type")" ] || die "no $(apk "$a" "$type") after the build"
      echo "phone-app: $(apk "$a" "$type")"
    done
    ;;
  test)
    guard
    # --continue: one module's failures don't hide another's results. Lint errors fail the run:
    # a missing permission there was a crash on the phone (Grove's unlock prompt).
    # kb-gate without its bundle: its tests and lint don't read it.
    run_gradle --continue :app:testDebugUnitTest :core:testDebugUnitTest :grove:testDebugUnitTest :prune:testDebugUnitTest :moss:testDebugUnitTest :moss-lock:testDebugUnitTest :kb-gate:testDebugUnitTest \
      :app:lintDebug :core:lintDebug :grove:lintDebug :prune:lintDebug :moss:lintDebug :moss-lock:lintDebug :kb-gate:lintDebug
    ;;
  install)
    [ "$which" != all ] || die "install one app at a time: pollen, grove, prune, moss, moss-lock or kb-gate"
    apk=$(apk "$which" release)
    [ -f "$apk" ] || apk=$(apk "$which" debug)
    [ -f "$apk" ] || apk=$(apk "$which" alpha)
    [ -f "$apk" ] || die "no APK yet: run 'phone-app build $which' first"
    case "$which" in
      grove) id=nixconf.grove data="its diary entries" ;;
      prune) id=nixconf.prune data="its change log (restore the categories first)" ;;
      moss) id=nixconf.moss data="its favourites, gestures and settings" ;;
      moss-lock) id=nixconf.moss.lock data="nothing (turn its accessibility service on again)" ;;
      kb-gate) id=nixconf.kbgate data="nothing" ;;
      *) id=nixconf.phone data="the app's drafts" ;;
    esac
    echo "phone-app: installing $apk"
    "$adb" install -r "$apk" ||
      die "adb install failed; a build signed with another key needs 'adb uninstall $id' first (that deletes $data)"
    ;;
  publish)
    [ -f "$release_apk" ] || die "no release APK: run 'phone-app build --release' first"
    [ -d "$state" ] ||
      die "$state does not exist: deploy dictation-server with preferences.dictation-server.phone.enable = true on this host first"
    [ -w "$state" ] && [ -d "$state/app" ] && [ -w "$state/app" ] ||
      die "$state and $state/app must be writable by $(id -un) (set up by dictation-server's phone profile)"
    app_url=$(jq -er '.appUrl' "$state/profile.json") || die "no appUrl in $state/profile.json"
    base=${app_url%/*}

    badging=$("$aapt2" dump badging "$release_apk") || die "cannot read $release_apk"
    code=$(sed -n "s/^package: .* versionCode='\([0-9]*\)'.*/\1/p" <<<"$badging")
    vname=$(sed -n "s/^package: .* versionName='\([^']*\)'.*/\1/p" <<<"$badging")
    [ -n "$code" ] || die "no versionCode in $release_apk"
    if old=$(jq -e '.versionCode' "$state/app.json" 2>/dev/null) && [ "$old" -ge "$code" ]; then
      echo "phone-app: warning: published versionCode $old >= $code; phones will not offer this build" >&2
    fi

    # versionCode and commit hash in the name, so phone downloads never collide.
    name=nixconf-phone-$code-$(printf '%s' "$vname" | tr -c 'A-Za-z0-9._-' '-').apk
    sha=$(sha256sum "$release_apk" | cut -d' ' -f1)
    cp "$release_apk" "$state/app/.$name.tmp"
    mv -f "$state/app/.$name.tmp" "$state/app/$name"
    jq -n --argjson versionCode "$code" --arg versionName "$vname" \
      --arg url "$base/app/$name" --arg sha256 "$sha" \
      '{versionCode: $versionCode, versionName: $versionName, url: $url, sha256: $sha256}' \
      >"$state/.app.json.tmp"
    mv -f "$state/.app.json.tmp" "$state/app.json"

    # Keep the last 3 APKs.
    for f in "$state"/app/nixconf-phone-*.apk; do
      if [ -e "$f" ]; then basename "$f"; fi
    done | sort -t- -k3 -n | head -n -3 | while read -r stale; do
      rm -f "$state/app/$stale"
    done
    echo "phone-app: published $vname ($code) as $base/app/$name"
    ;;
  *) usage ;;
esac
