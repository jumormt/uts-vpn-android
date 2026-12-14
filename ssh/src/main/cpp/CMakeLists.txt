cmake_minimum_required(VERSION 3.22.1)
project(uts_ghostty LANGUAGES CXX)

# Use Tinyhack SSH v1.6.0's exact C headers and precompiled Ghostty VT core.
# Extract only the terminal library, never build its bundled shell or utilities.
set(rev 821695ccd20c1f6dd6b72f695e09f87a5aec6680)
set(cache "${CMAKE_CURRENT_SOURCE_DIR}/../../../build/ghostty")
set(root "${cache}/tinyhack-ssh-${rev}/native/ghostty")
set(archive "${cache}/tinyhack.tar.gz")
set(lib "${root}/lib/${ANDROID_ABI}/libghostty-vt.a")
file(MAKE_DIRECTORY "${cache}")
file(LOCK "${cache}/extract.lock" GUARD PROCESS TIMEOUT 300)
if(NOT EXISTS "${lib}")
    file(DOWNLOAD "https://codeload.github.com/yohanes/tinyhack-ssh/tar.gz/${rev}"
        "${archive}" TLS_VERIFY ON
        EXPECTED_HASH SHA256=d46c0f98c0cb277731af8d6caea7116a39bc45046bebdb22b944f97123585c07)
    file(ARCHIVE_EXTRACT INPUT "${archive}" DESTINATION "${cache}"
         PATTERNS "tinyhack-ssh-${rev}/native/ghostty/*")
endif()
file(SHA256 "${lib}" digest)
if(NOT digest STREQUAL "bed34f92972f42da1629b734a0c30e9e108f72e51f3b7428626aa20e260b4ae3")
    message(FATAL_ERROR "Unexpected Ghostty archive")
endif()
add_library(uts_ghostty SHARED ghostty.cpp)
target_compile_features(uts_ghostty PRIVATE cxx_std_17)
target_compile_options(uts_ghostty PRIVATE -Wall -Wextra -fvisibility=hidden)
target_include_directories(uts_ghostty PRIVATE "${root}/include")
target_link_options(uts_ghostty PRIVATE -Wl,--exclude-libs,ALL -Wl,-z,max-page-size=16384)
target_link_libraries(uts_ghostty PRIVATE "${lib}" log android)
