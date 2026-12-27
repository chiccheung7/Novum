#!/usr/bin/env bash
set -euo pipefail

SOURCE_DIR="${NOVUM_SOURCE_DIR:-/source}"
WORK_DIR="${NOVUM_WORK_DIR:-/workspace}"
OUTPUT_DIR="${NOVUM_OUTPUT_DIR:-/output}"
EXCLUDES_FILE="${NOVUM_EXCLUDES_FILE:-/usr/local/share/novum/sync-excludes}"
: "${ANDROID_HOME:?ANDROID_HOME must point to the container Android SDK}"
: "${GRADLE_USER_HOME:=/gradle-cache}"
: "${HOME:=/home/novum}"
export GRADLE_USER_HOME HOME

if [[ ! -f "$SOURCE_DIR/settings.gradle.kts" || ! -f "$SOURCE_DIR/gradlew" ]]; then
    echo 'Mount the Novum source directory at /source before running this image.' >&2
    exit 2
fi
if [[ "$(realpath -m "$SOURCE_DIR")" == "$(realpath -m "$WORK_DIR")" ]]; then
    echo 'Source and build workspace must be separate directories.' >&2
    exit 2
fi

# Docker starts as root only to initialize volumes; builds run as the host's UID/GID.
if [[ "$(id -u)" == 0 ]]; then
    uid="${NOVUM_UID:-1000}"
    gid="${NOVUM_GID:-1000}"
    if [[ ! "$uid" =~ ^[1-9][0-9]*$ || ! "$gid" =~ ^[1-9][0-9]*$ ]]; then
        echo 'NOVUM_UID and NOVUM_GID must be positive, non-root numeric IDs.' >&2
        exit 2
    fi
    groupmod --non-unique --gid "$gid" novum
    usermod --non-unique --uid "$uid" --gid "$gid" novum
    for directory in "$WORK_DIR" "$GRADLE_USER_HOME" "$HOME" "$OUTPUT_DIR"; do
        mkdir -p "$directory"
        if [[ "$(stat -c %u:%g "$directory")" != "$uid:$gid" ]]; then
            chown -R "$uid:$gid" "$directory"
        fi
    done
    exec gosu "$uid:$gid" "$0" "$@"
fi

mkdir -p "$WORK_DIR" "$OUTPUT_DIR" "$GRADLE_USER_HOME"
rsync -a --no-owner --no-group --delete --chmod=u+rwX,go+rX \
    --exclude-from="$EXCLUDES_FILE" "$SOURCE_DIR/" "$WORK_DIR/"
# Never import the host SDK path or release signing configuration.
printf 'sdk.dir=%s\n' "$ANDROID_HOME" > "$WORK_DIR/local.properties"
for script in gradlew ffmpeg-decoder/build.sh ffmpeg-decoder/decoder/src/main/jni/build_ffmpeg.sh; do
    if [[ -f "$WORK_DIR/$script" ]]; then
        sed -i 's/\r$//' "$WORK_DIR/$script"
        chmod +x "$WORK_DIR/$script"
    fi
done
cd "$WORK_DIR"

export_outputs() {
    local module kind relative
    for module in app benchmark core/* feature/* libass-media ffmpeg-decoder/decoder; do
        [[ -d "$module" ]] || continue
        for kind in outputs reports test-results; do
            relative="$module/build/$kind"
            if [[ -d "$relative" ]]; then
                mkdir -p "$OUTPUT_DIR/$relative"
                rsync -a --no-owner --no-group --delete "$relative/" "$OUTPUT_DIR/$relative/" || return $?
            fi
        done
    done
    if [[ -f app/libs/media3-ffmpeg-decoder.aar ]]; then
        mkdir -p "$OUTPUT_DIR/app/libs"
        cp app/libs/media3-ffmpeg-decoder.aar "$OUTPUT_DIR/app/libs/" || return $?
    fi
}
finish() {
    local status=$? export_status=0
    trap - EXIT
    export_outputs || export_status=$?
    if [[ "$status" == 0 && "$export_status" != 0 ]]; then status=$export_status; fi
    exit "$status"
}
trap finish EXIT

if [[ "${1:-}" == ffmpeg ]]; then
    shift
    if [[ "$#" != 0 ]]; then
        echo 'The ffmpeg command takes no arguments; use the native image.' >&2
        exit 2
    fi
    bash ffmpeg-decoder/build.sh
elif [[ "${1:-}" == bash ]]; then
    "$@"
else
    if [[ "$#" == 0 ]]; then set -- :app:assembleDebug; fi
    # An incremental KSP run can leave an empty classes directory on its own classpath.
    # Gradle then adds a snapshot on the next run. Keep all generated classes and caches.
    for classes in {app,core/*,feature/*}/build/generated/ksp/{debug,release}/classes; do
        if [[ -d "$classes" && ! -L "$classes" ]]; then
            rmdir --ignore-fail-on-non-empty -- "$classes"
        fi
    done
    bash ./gradlew --no-daemon --max-workers=2 --console=plain "$@"
fi
