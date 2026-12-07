set -euo pipefail

native_path() {
    cygpath -aw "$1"
}

logs="$CAT_DISK_CI_OUTPUT"
mkdir -p "$logs"
installer=$(find app/build/compose/binaries/main -name '*.msi' -print)
test -f "$installer"

install="$RUNNER_TEMP/cat-disk-installed"
MSYS2_ARG_CONV_EXCL='*' msiexec.exe /i "$(native_path "$installer")" /qn /norestart \
    "INSTALLDIR=$(native_path "$install")" /l*v "$(native_path "$logs/msi.log")"
launcher="$install/Cat Disk.exe"
if [[ ! -f "$launcher" ]]; then
    program_files=$(cygpath -u "${PROGRAMFILES:-${ProgramFiles:-C:\Program Files}}")
    launcher="$program_files/Cat Disk/Cat Disk.exe"
fi
test -f "$launcher"
app_files="$(dirname "$launcher")/app"
tr -d '\r' < "$app_files/Cat Disk.cfg" | grep -Fx 'app.mainclass=app.catdisk.DesktopMainKt'

smoke_jar="$RUNNER_TEMP/native-smoke.jar"
jar --create --file "$(native_path "$smoke_jar")" -C app/build/classes/kotlin/desktop/test .
classpath="$(native_path "$smoke_jar");$(native_path "$app_files")/*"

export SKIKO_RENDER_API=SOFTWARE
export LOCALAPPDATA
LOCALAPPDATA=$(native_path "$(mktemp -d "$RUNNER_TEMP/cat-disk-app-data.XXXXXX")")
CAT_DISK_CI_OUTPUT=$(native_path "$logs")
CAT_DISK_TEST_APP_DIR=$(native_path "$CAT_DISK_TEST_APP_DIR")
CAT_DISK_TEST_FIXTURE_DIR=$(native_path "$CAT_DISK_TEST_FIXTURE_DIR")
MSYS2_ARG_CONV_EXCL='*' pwsh -NoLogo -NoProfile -File "$(native_path .github/windows-smoke.ps1)" \
    -Launcher "$(native_path "$launcher")" -ClassPath "$classpath"
