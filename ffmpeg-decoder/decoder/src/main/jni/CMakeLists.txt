#
# Copyright 2021 The Android Open Source Project
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#      http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.
#

# LINT.IfChange
cmake_minimum_required(VERSION 3.21.0 FATAL_ERROR)
# LINT.ThenChange(../../../build.gradle.kts)

# Enable C++11 features.
set(CMAKE_CXX_STANDARD 11)

project(libffmpegJNI C CXX)

set(ffmpeg_location "${CMAKE_CURRENT_SOURCE_DIR}/ffmpeg-6.0.1")
set(ffmpeg_binaries "${ffmpeg_location}/android-libs/${ANDROID_ABI}")

if(NOT EXISTS "${ffmpeg_binaries}/.novum-build-fingerprint")
    message(FATAL_ERROR "Run ffmpeg-decoder/build.sh --native-only for ${ANDROID_ABI} before assembling the AAR")
endif()

foreach(ffmpeg_lib avutil swresample swscale avcodec)
    set(ffmpeg_lib_filename lib${ffmpeg_lib}.a)
    set(ffmpeg_lib_file_path ${ffmpeg_binaries}/${ffmpeg_lib_filename})
    add_library(
            ${ffmpeg_lib}
            STATIC
            IMPORTED)
    set_target_properties(
            ${ffmpeg_lib} PROPERTIES
            IMPORTED_LOCATION
            ${ffmpeg_lib_file_path})
endforeach()

set(dav1d_binaries "${CMAKE_CURRENT_SOURCE_DIR}/dav1d-1.5.5/android-libs/${ANDROID_ABI}")
if(NOT EXISTS "${dav1d_binaries}/.novum-build-fingerprint")
    message(FATAL_ERROR "Missing pinned dav1d ${ANDROID_ABI}; rebuild with ffmpeg-decoder/build.sh --native-only")
endif()
add_library(dav1d STATIC IMPORTED)
set_target_properties(dav1d PROPERTIES IMPORTED_LOCATION "${dav1d_binaries}/lib/libdav1d.a")

# Only installed public headers. On Windows the source tree's VERSION file shadows C++ <version>.
include_directories("${ffmpeg_binaries}/include")
find_library(android_log_lib log)

# Opt-in test library only. It exercises the production cache against real libswscale.
option(NOVUM_FFMPEG_NATIVE_TESTS "Build native conversion-cache regression tests" OFF)
if(NOVUM_FFMPEG_NATIVE_TESTS)
    add_library(ffmpegVideoCacheTest SHARED ../../androidTest/jni/video_conversion_cache_test.cc)
    target_include_directories(ffmpegVideoCacheTest PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}")
    target_link_libraries(ffmpegVideoCacheTest PRIVATE swscale avutil)
    target_link_options(ffmpegVideoCacheTest PRIVATE "-Wl,--exclude-libs,ALL")
    add_library(ffmpegVideoSurfaceTest SHARED
        ../../androidTest/jni/video_surface_renderer_test.cc video_surface_renderer.cc)
    target_include_directories(ffmpegVideoSurfaceTest PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}")
    target_link_libraries(ffmpegVideoSurfaceTest PRIVATE android EGL GLESv2 swscale avutil)
    target_link_options(ffmpegVideoSurfaceTest PRIVATE "-Wl,--exclude-libs,ALL")
endif()

add_library(ffmpegJNI
            SHARED
            ffmpeg_jni.cc
            ffmpeg_video_jni.cc
            video_surface_renderer.cc)

set_target_properties(ffmpegJNI PROPERTIES
                      CXX_VISIBILITY_PRESET hidden
                      VISIBILITY_INLINES_HIDDEN ON)

# NDK r26 defaults to 4 KB ELF segments. The final shared library must also
# load on Android devices using 16 KB memory pages.
target_link_options(ffmpegJNI PRIVATE
                    "-Wl,--exclude-libs,ALL"
                    "-Wl,-z,max-page-size=16384"
                    "-Wl,-z,common-page-size=16384")

target_link_libraries(ffmpegJNI
                      PRIVATE android
                      PRIVATE EGL
                      PRIVATE GLESv2
                      PRIVATE swresample
                      PRIVATE swscale
                      PRIVATE avcodec
                      PRIVATE dav1d
                      PRIVATE avutil
                      PRIVATE ${android_log_lib})

# Additional flags needed for "arm64-v8a" from NDK 23.1.7779620 and above.
# See https://github.com/google/ExoPlayer/issues/9933#issuecomment-1029775358.
if(ANDROID_ABI STREQUAL "arm64-v8a")
    target_link_options(ffmpegJNI PRIVATE "-Wl,-Bsymbolic")
endif()

