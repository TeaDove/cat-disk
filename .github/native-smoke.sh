set -euo pipefail

native_path() {
    if [[ "$RUNNER_OS" == Windows ]]; then cygpath -aw "$1"; else printf '%s\n' "$1"; fi
}

stop_launcher() {
    if [[ -n "${gui_pid:-}" ]]; then
        kill "$gui_pid" 2>/dev/null || true
        wait "$gui_pid" 2>/dev/null || true
    fi
}

cleanup() {
    stop_launcher
    if [[ -n "${mounted:-}" ]]; then hdiutil detach "$mounted" >> "$logs/mount.log" 2>&1 || true; fi
}

extension=$1
logs="$CAT_DISK_CI_OUTPUT"
stage="$RUNNER_TEMP/cat-disk-unpacked"
mkdir -p "$stage" "$logs"
trap cleanup EXIT
installer=$(find app/build/compose/binaries/main -name "*.$extension" -print)
test -f "$installer"

if [[ "$extension" == dmg ]]; then
    mount="$RUNNER_TEMP/cat-disk-mounted"
    mkdir -p "$mount"
    hdiutil attach "$installer" -readonly -nobrowse -mountpoint "$mount" | tee "$logs/mount.log"
    mounted="$mount"
    bundle="$stage/Cat Disk.app"
    ditto "$mount/Cat Disk.app" "$bundle"
    launcher="$bundle/Contents/MacOS/Cat Disk"
    app_files="$bundle/Contents/app"
    separator=:
else
    install="$RUNNER_TEMP/cat-disk-installed"
    MSYS2_ARG_CONV_EXCL='*' msiexec.exe /i "$(native_path "$installer")" /qn /norestart \
        "INSTALLDIR=$(native_path "$install")" /l*v "$(native_path "$logs/msi.log")"
    launcher="$install/Cat Disk.exe"
    if [[ ! -f "$launcher" ]]; then
        program_files=$(cygpath -u "${PROGRAMFILES:-${ProgramFiles:-C:\Program Files}}")
        launcher="$program_files/Cat Disk/Cat Disk.exe"
    fi
    if [[ ! -f "$launcher" ]]; then
        printf '%s\n' 'Windows Installer did not place Cat Disk.exe in either installation directory' >&2
        exit 1
    fi
    app_files="$(dirname "$launcher")/app"
    separator=';'
fi

config="$app_files/Cat Disk.cfg"
test -f "$config"
test -f "$launcher"
smoke_jar="$RUNNER_TEMP/native-smoke.jar"
jar --create --file "$(native_path "$smoke_jar")" -C app/build/classes/kotlin/desktop/test .
classpath="$(native_path "$smoke_jar")$separator$(native_path "$app_files")/*"
java --enable-native-access=ALL-UNNAMED -cp "$classpath" app.catdisk.NativePackageSmokeKt seed \
    | tee "$logs/seed.log"

export SKIKO_RENDER_API=SOFTWARE
"$launcher" > "$logs/launcher.log" 2>&1 &
gui_pid=$!
java --enable-native-access=ALL-UNNAMED -cp "$classpath" app.catdisk.NativePackageSmokeKt await-scan \
    | tee "$logs/scan.log"
stop_launcher
gui_pid=

if [[ "$extension" == msi ]]; then
    cp -a "$(dirname "$launcher")/." "$stage/"
    launcher="$stage/Cat Disk.exe"
    app_files="$stage/app"
    config="$app_files/Cat Disk.cfg"
fi

cp "$smoke_jar" "$app_files/native-smoke.jar"
awk '
    /^app.mainclass=/ {
        print "app.mainclass=app.catdisk.NativePackageSmokeKt"
        print "app.classpath=$APPDIR/native-smoke.jar"
        next
    }
    { print }
' "$config" > "$config.smoke"
mv "$config.smoke" "$config"
if [[ "$extension" == dmg ]]; then
    codesign --force --deep --sign - "$bundle" > "$logs/codesign-smoke.log" 2>&1
fi

export CAT_DISK_PACKAGE_ROOT
CAT_DISK_PACKAGE_ROOT=$(native_path "$stage")
export CAT_DISK_PACKAGE_RESULT
CAT_DISK_PACKAGE_RESULT=$(native_path "$logs/bundled-inference.log")
"$launcher" infer > "$logs/inference-launcher.log" 2>&1
cat "$logs/bundled-inference.log"
grep -Fx 'Packaged workflow passed' "$logs/bundled-inference.log"
