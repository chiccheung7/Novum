# syntax=docker/dockerfile:1
# Android SDK command-line tools metadata:
# https://dl.google.com/android/repository/repository2-1.xml
FROM eclipse-temurin:17-jdk-jammy AS android-base

ARG ACCEPT_ANDROID_SDK_LICENSES=no
ARG ANDROID_PLATFORM=android-37.1
ARG ANDROID_BUILD_TOOLS=36.0.0
ARG CMDLINE_TOOLS_ARCHIVE=commandlinetools-linux-16111833_latest.zip
ARG CMDLINE_TOOLS_SHA1=e025545c62a8e64c7559119566a569fb1dec5f60

ENV ANDROID_HOME=/opt/android-sdk \
    ANDROID_SDK_ROOT=/opt/android-sdk \
    GRADLE_USER_HOME=/gradle-cache \
    HOME=/home/novum \
    LANG=C.UTF-8
ENV PATH="${ANDROID_HOME}/cmdline-tools/latest/bin:${ANDROID_HOME}/platform-tools:${PATH}"

# An explicit build argument records that the builder has reviewed the SDK terms.
RUN test "$ACCEPT_ANDROID_SDK_LICENSES" = yes || \
    { echo 'Review the Android SDK terms, then build with --build-arg ACCEPT_ANDROID_SDK_LICENSES=yes.' >&2; exit 1; }
RUN apt-get update && apt-get install -y --no-install-recommends \
        ca-certificates curl unzip rsync gosu \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --gid 1000 novum \
    && useradd --uid 1000 --gid novum --create-home novum
RUN curl --fail --location --retry 3 \
        "https://dl.google.com/android/repository/${CMDLINE_TOOLS_ARCHIVE}" -o /tmp/sdk-tools.zip \
    && echo "${CMDLINE_TOOLS_SHA1}  /tmp/sdk-tools.zip" | sha1sum --check - \
    && mkdir -p "${ANDROID_HOME}/cmdline-tools" \
    && unzip -q /tmp/sdk-tools.zip -d "${ANDROID_HOME}/cmdline-tools" \
    && mv "${ANDROID_HOME}/cmdline-tools/cmdline-tools" "${ANDROID_HOME}/cmdline-tools/latest" \
    && rm /tmp/sdk-tools.zip
# The pipeline's status is sdkmanager's status (the default shell has no pipefail).
RUN yes | sdkmanager --sdk_root="${ANDROID_HOME}" --licenses >/dev/null
RUN sdkmanager --sdk_root="${ANDROID_HOME}" \
        "platforms;${ANDROID_PLATFORM}" "build-tools;${ANDROID_BUILD_TOOLS}" platform-tools

COPY tools/docker/entrypoint.sh /usr/local/bin/novum-build
COPY tools/docker/prepare-ksp.sh /usr/local/bin/novum-prepare-ksp
COPY tools/docker/sync-excludes /usr/local/share/novum/sync-excludes
RUN sed -i 's/\r$//' /usr/local/bin/novum-build /usr/local/bin/novum-prepare-ksp /usr/local/share/novum/sync-excludes \
    && chmod +x /usr/local/bin/novum-build /usr/local/bin/novum-prepare-ksp \
    && mkdir -p /source /workspace /gradle-cache /output
WORKDIR /workspace
ENTRYPOINT ["/usr/local/bin/novum-build"]
CMD [":app:assembleDebug"]

# Optional native toolchain; ordinary APK builds do not need the NDK.
FROM android-base AS ffmpeg
RUN apt-get update && apt-get install -y --no-install-recommends \
        build-essential perl pkg-config yasm python3 \
    && rm -rf /var/lib/apt/lists/*
RUN sdkmanager --sdk_root="${ANDROID_HOME}" "ndk;26.3.11579264" "cmake;3.22.1"
# The SDK installer can leave executables at 0744. Builds run as novum.
RUN find "$ANDROID_HOME/build-tools" "$ANDROID_HOME/platform-tools" "$ANDROID_HOME/ndk" "$ANDROID_HOME/cmake" \
    -type f -perm -0100 ! -perm -0001 -exec chmod a+x {} +
CMD ["ffmpeg"]

# Keep the lightweight stage as the default Docker build target.
FROM android-base AS dev
RUN find "$ANDROID_HOME/build-tools" "$ANDROID_HOME/platform-tools" \
    -type f -perm -0100 ! -perm -0001 -exec chmod a+x {} +
