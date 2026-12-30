cmake_minimum_required(VERSION 3.22)
project(hexspeech LANGUAGES C CXX)

include(FetchContent)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "Link Whisper and ggml into the JNI library" FORCE)
set(WHISPER_BUILD_TESTS OFF CACHE BOOL "")
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "")
set(WHISPER_BUILD_SERVER OFF CACHE BOOL "")
set(GGML_NATIVE OFF CACHE BOOL "")
set(GGML_OPENMP OFF CACHE BOOL "")
set(GGML_LLAMAFILE OFF CACHE BOOL "")
set(GGML_CPU_ARM_ARCH armv8-a CACHE STRING "")
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
# Interactive decoding needs optimized kernels even in the debuggable APK.
add_compile_options($<$<CONFIG:Debug>:-O2>)
# Only the JNI entry points (JNIEXPORT) are exported; unused code, such as ggml's backend loader, is dropped.
set(CMAKE_C_VISIBILITY_PRESET hidden)
set(CMAKE_CXX_VISIBILITY_PRESET hidden)
set(CMAKE_VISIBILITY_INLINES_HIDDEN ON)
add_compile_options(-fvisibility=hidden -ffunction-sections -fdata-sections)
# Keep local build paths (the builder's home, worktree and build directory) out of the shipped
# libraries: __FILE__ and debug info record paths relative to "." instead.
add_compile_options("-ffile-prefix-map=${CMAKE_SOURCE_DIR}=." "-ffile-prefix-map=${CMAKE_BINARY_DIR}=."
    "-fdebug-prefix-map=${CMAKE_SOURCE_DIR}=." "-fdebug-prefix-map=${CMAKE_BINARY_DIR}=."
    "-fmacro-prefix-map=${CMAKE_SOURCE_DIR}=." "-fmacro-prefix-map=${CMAKE_BINARY_DIR}=.")
# A keyboard's process should not carry code that forks, executes programs, sets a ptracer or loads shared objects from
# a path: the patch keeps ggml_abort's backtrace in process (stock ggml forks gdb or lldb). A bump it no longer fits fails.
# whisper-state-timings.patch reads a decode's encoder and decoder time from its own state, and whisper-threadpool.patch
# lets a decode's state run on a thread pool kept with the model, which dictation keeps and Labs › Diagnostics compares.
# whisper-language-choice.patch lets Labs › Automatic listens for the language pick a decode's language among a few, from
# the first window the decode encodes anyway.
find_program(PATCH_EXECUTABLE patch REQUIRED)
FetchContent_Declare(whisper_cpp
    URL https://codeload.github.com/ggml-org/whisper.cpp/tar.gz/d1be6fde11ac6e0407606b4e42fe72d34add8037
    URL_HASH SHA256=645445da884df6dbd52b30f82d7be7c01d1767c938714e477e786b88d529e9f4
    TLS_VERIFY ON
    PATCH_COMMAND ${PATCH_EXECUTABLE} -p1 -N -t -F0 -i ${CMAKE_CURRENT_LIST_DIR}/ggml-no-debugger.patch
          COMMAND ${PATCH_EXECUTABLE} -p1 -N -t -F0 -i ${CMAKE_CURRENT_LIST_DIR}/whisper-state-timings.patch
          COMMAND ${PATCH_EXECUTABLE} -p1 -N -t -F0 -i ${CMAKE_CURRENT_LIST_DIR}/whisper-threadpool.patch
          COMMAND ${PATCH_EXECUTABLE} -p1 -N -t -F0 -i ${CMAKE_CURRENT_LIST_DIR}/whisper-language-choice.patch)
FetchContent_MakeAvailable(whisper_cpp)

add_library(hexspeech SHARED hexspeech.cpp)
target_compile_features(hexspeech PRIVATE cxx_std_17)
target_link_libraries(hexspeech PRIVATE whisper android log)
target_link_options(hexspeech PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL)
add_custom_command(TARGET hexspeech POST_BUILD VERBATIM
    COMMAND ${CMAKE_COMMAND} -DNM=${CMAKE_NM} -DLIB=$<TARGET_FILE:hexspeech> -P ${CMAKE_CURRENT_LIST_DIR}/check-imports.cmake)

# The same speech library built for newer processors (armv8.2-a+dotprod+fp16): libhexspeech_v82.so carries the
# dot-product and half-precision kernels the armv8-a baseline above cannot use. SpeechLibrary.kt loads it only
# when every core advertises those features (and falls back to the baseline when it will not load); the "v82" in
# its name is what Labs › Diagnostics already calls newer-processor build. A second, separate CMake build (the
# English library's pattern below) because one build's ggml can carry only one GGML_CPU_ARM_ARCH; the static
# archives, hidden visibility and import check are the baseline's own.
include(ExternalProject)
# The ExternalProject builds below compile fetched sources under this build directory; mapping it to
# "." (and the C/CXX flags of each build) keeps their local paths out of the shipped libraries too.
set(HEX_PREFIX_MAP_FLAGS "-ffile-prefix-map=${CMAKE_BINARY_DIR}=. -fdebug-prefix-map=${CMAKE_BINARY_DIR}=. -fmacro-prefix-map=${CMAKE_BINARY_DIR}=.")
set(HEXSPEECH_V82_FLAGS "-fvisibility=hidden -ffunction-sections -fdata-sections ${HEX_PREFIX_MAP_FLAGS}")
ExternalProject_Add(whisper_v82_cpp
    URL https://codeload.github.com/ggml-org/whisper.cpp/tar.gz/d1be6fde11ac6e0407606b4e42fe72d34add8037
    URL_HASH SHA256=645445da884df6dbd52b30f82d7be7c01d1767c938714e477e786b88d529e9f4
    TLS_VERIFY ON
    DOWNLOAD_EXTRACT_TIMESTAMP ON
    PATCH_COMMAND ${PATCH_EXECUTABLE} -p1 -N -t -F0 -i ${CMAKE_CURRENT_LIST_DIR}/ggml-no-debugger.patch
          COMMAND ${PATCH_EXECUTABLE} -p1 -N -t -F0 -i ${CMAKE_CURRENT_LIST_DIR}/whisper-state-timings.patch
          COMMAND ${PATCH_EXECUTABLE} -p1 -N -t -F0 -i ${CMAKE_CURRENT_LIST_DIR}/whisper-threadpool.patch
          COMMAND ${PATCH_EXECUTABLE} -p1 -N -t -F0 -i ${CMAKE_CURRENT_LIST_DIR}/whisper-language-choice.patch
    CMAKE_ARGS -DCMAKE_TOOLCHAIN_FILE=${CMAKE_TOOLCHAIN_FILE} -DANDROID_ABI=${ANDROID_ABI}
        -DANDROID_PLATFORM=${ANDROID_PLATFORM} -DANDROID_STL=${ANDROID_STL}
        -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=${ANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES}
        -DCMAKE_MAKE_PROGRAM=${CMAKE_MAKE_PROGRAM} -DCMAKE_BUILD_TYPE=Release -DCMAKE_POSITION_INDEPENDENT_CODE=ON
        "-DCMAKE_C_FLAGS=${HEXSPEECH_V82_FLAGS}" "-DCMAKE_CXX_FLAGS=${HEXSPEECH_V82_FLAGS} -fvisibility-inlines-hidden"
        -DBUILD_SHARED_LIBS=OFF -DWHISPER_BUILD_TESTS=OFF -DWHISPER_BUILD_EXAMPLES=OFF -DWHISPER_BUILD_SERVER=OFF
        -DGGML_NATIVE=OFF -DGGML_OPENMP=OFF -DGGML_LLAMAFILE=OFF
        -DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod+fp16
    INSTALL_COMMAND ""
    BUILD_BYPRODUCTS <BINARY_DIR>/src/libwhisper.a <BINARY_DIR>/ggml/src/libggml.a
        <BINARY_DIR>/ggml/src/libggml-cpu.a <BINARY_DIR>/ggml/src/libggml-base.a)
ExternalProject_Get_Property(whisper_v82_cpp SOURCE_DIR BINARY_DIR)
add_library(hexspeech_v82 SHARED hexspeech.cpp)
add_dependencies(hexspeech_v82 whisper_v82_cpp)
target_compile_features(hexspeech_v82 PRIVATE cxx_std_17)
target_include_directories(hexspeech_v82 PRIVATE ${SOURCE_DIR}/include ${SOURCE_DIR}/ggml/include)
target_link_libraries(hexspeech_v82 PRIVATE -Wl,--start-group ${BINARY_DIR}/src/libwhisper.a
    ${BINARY_DIR}/ggml/src/libggml.a ${BINARY_DIR}/ggml/src/libggml-cpu.a
    ${BINARY_DIR}/ggml/src/libggml-base.a -Wl,--end-group android log)
target_link_options(hexspeech_v82 PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL)
add_custom_command(TARGET hexspeech_v82 POST_BUILD VERBATIM
    COMMAND ${CMAKE_COMMAND} -DNM=${CMAKE_NM} -DLIB=$<TARGET_FILE:hexspeech_v82> -P ${CMAKE_CURRENT_LIST_DIR}/check-imports.cmake)

# Parakeet and Cohere use the desktop transcribe.cpp pin in a library of their own,
# libhexenglish.so, loaded on demand. It vendors its own ggml, which builds whisper.cpp's targets'
# names, so it is a separate CMake build. The same patch keeps ggml_abort in process, and a second one leaves only
# Parakeet and Cohere v2 in the registry and forwards cancellation to the CPU backend.
# Both patches must apply cleanly.
set(HEXENGLISH_FLAGS "-fvisibility=hidden -ffunction-sections -fdata-sections ${HEX_PREFIX_MAP_FLAGS}")
ExternalProject_Add(transcribe_cpp
    URL https://codeload.github.com/anomalyco/transcribe.cpp/tar.gz/e5570b1e4584eacfb075d245366dc22a940e0f6e
    URL_HASH SHA256=bf3057dfcc8f30fb6a65037429923876ac93822a171c4ad92f56b2a7b1fd0b96
    TLS_VERIFY ON
    DOWNLOAD_EXTRACT_TIMESTAMP ON
    PATCH_COMMAND ${PATCH_EXECUTABLE} -p1 -N -t -F0 -i ${CMAKE_CURRENT_LIST_DIR}/ggml-no-debugger.patch
        COMMAND ${PATCH_EXECUTABLE} -p1 -N -t -F0 -i ${CMAKE_CURRENT_LIST_DIR}/transcribe-speech.patch
    CMAKE_ARGS -DCMAKE_TOOLCHAIN_FILE=${CMAKE_TOOLCHAIN_FILE} -DANDROID_ABI=${ANDROID_ABI}
        -DANDROID_PLATFORM=${ANDROID_PLATFORM} -DANDROID_STL=${ANDROID_STL}
        -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=${ANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES}
        -DCMAKE_MAKE_PROGRAM=${CMAKE_MAKE_PROGRAM} -DCMAKE_BUILD_TYPE=Release -DCMAKE_POSITION_INDEPENDENT_CODE=ON
        "-DCMAKE_C_FLAGS=${HEXENGLISH_FLAGS}" "-DCMAKE_CXX_FLAGS=${HEXENGLISH_FLAGS} -fvisibility-inlines-hidden"
        -DTRANSCRIBE_BUILD_TESTS=OFF -DTRANSCRIBE_BUILD_EXAMPLES=OFF -DTRANSCRIBE_BUILD_TOOLS=OFF -DTRANSCRIBE_METAL=OFF
        -DTRANSCRIBE_VULKAN=OFF -DTRANSCRIBE_USE_SYSTEM_BLAS=OFF -DTRANSCRIBE_USE_OPENMP=OFF -DTRANSCRIBE_BUILD_SHARED=OFF
        -DTRANSCRIBE_GGML_BACKEND_DL=OFF -DTRANSCRIBE_INSTALL=OFF -DGGML_NATIVE=OFF -DGGML_OPENMP=OFF -DGGML_LLAMAFILE=OFF
        -DGGML_CPU_ARM_ARCH=armv8-a
    INSTALL_COMMAND ""
    BUILD_BYPRODUCTS <BINARY_DIR>/src/libtranscribe.a <BINARY_DIR>/ggml/src/libggml.a
        <BINARY_DIR>/ggml/src/libggml-cpu.a <BINARY_DIR>/ggml/src/libggml-base.a)
ExternalProject_Get_Property(transcribe_cpp SOURCE_DIR BINARY_DIR)
add_library(hexenglish SHARED hexenglish.cpp)
add_dependencies(hexenglish transcribe_cpp)
target_compile_features(hexenglish PRIVATE cxx_std_17)
target_include_directories(hexenglish PRIVATE ${SOURCE_DIR}/include)
target_link_libraries(hexenglish PRIVATE -Wl,--start-group ${BINARY_DIR}/src/libtranscribe.a ${BINARY_DIR}/ggml/src/libggml.a
    ${BINARY_DIR}/ggml/src/libggml-cpu.a ${BINARY_DIR}/ggml/src/libggml-base.a -Wl,--end-group android log)
target_link_options(hexenglish PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL)
add_custom_command(TARGET hexenglish POST_BUILD VERBATIM
    COMMAND ${CMAKE_COMMAND} -DNM=${CMAKE_NM} -DLIB=$<TARGET_FILE:hexenglish> -P ${CMAKE_CURRENT_LIST_DIR}/check-imports.cmake)

# The English library's newer-processor twin (libhexenglish_v82.so), built and chosen exactly as libhexspeech_v82
# above is: the same separate-build pattern the baseline just used, with transcribe.cpp's own ggml at
# armv8.2-a+dotprod+fp16. SpeechLibrary.kt loads it only where every core advertises those features.
ExternalProject_Add(transcribe_v82_cpp
    URL https://codeload.github.com/anomalyco/transcribe.cpp/tar.gz/e5570b1e4584eacfb075d245366dc22a940e0f6e
    URL_HASH SHA256=bf3057dfcc8f30fb6a65037429923876ac93822a171c4ad92f56b2a7b1fd0b96
    TLS_VERIFY ON
    DOWNLOAD_EXTRACT_TIMESTAMP ON
    PATCH_COMMAND ${PATCH_EXECUTABLE} -p1 -N -t -F0 -i ${CMAKE_CURRENT_LIST_DIR}/ggml-no-debugger.patch
        COMMAND ${PATCH_EXECUTABLE} -p1 -N -t -F0 -i ${CMAKE_CURRENT_LIST_DIR}/transcribe-speech.patch
    CMAKE_ARGS -DCMAKE_TOOLCHAIN_FILE=${CMAKE_TOOLCHAIN_FILE} -DANDROID_ABI=${ANDROID_ABI}
        -DANDROID_PLATFORM=${ANDROID_PLATFORM} -DANDROID_STL=${ANDROID_STL}
        -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=${ANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES}
        -DCMAKE_MAKE_PROGRAM=${CMAKE_MAKE_PROGRAM} -DCMAKE_BUILD_TYPE=Release -DCMAKE_POSITION_INDEPENDENT_CODE=ON
        "-DCMAKE_C_FLAGS=${HEXENGLISH_FLAGS}" "-DCMAKE_CXX_FLAGS=${HEXENGLISH_FLAGS} -fvisibility-inlines-hidden"
        -DTRANSCRIBE_BUILD_TESTS=OFF -DTRANSCRIBE_BUILD_EXAMPLES=OFF -DTRANSCRIBE_BUILD_TOOLS=OFF -DTRANSCRIBE_METAL=OFF
        -DTRANSCRIBE_VULKAN=OFF -DTRANSCRIBE_USE_SYSTEM_BLAS=OFF -DTRANSCRIBE_USE_OPENMP=OFF -DTRANSCRIBE_BUILD_SHARED=OFF
        -DTRANSCRIBE_GGML_BACKEND_DL=OFF -DTRANSCRIBE_INSTALL=OFF -DGGML_NATIVE=OFF -DGGML_OPENMP=OFF -DGGML_LLAMAFILE=OFF
        -DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod+fp16
    INSTALL_COMMAND ""
    BUILD_BYPRODUCTS <BINARY_DIR>/src/libtranscribe.a <BINARY_DIR>/ggml/src/libggml.a
        <BINARY_DIR>/ggml/src/libggml-cpu.a <BINARY_DIR>/ggml/src/libggml-base.a)
ExternalProject_Get_Property(transcribe_v82_cpp SOURCE_DIR BINARY_DIR)
add_library(hexenglish_v82 SHARED hexenglish.cpp)
add_dependencies(hexenglish_v82 transcribe_v82_cpp)
target_compile_features(hexenglish_v82 PRIVATE cxx_std_17)
target_include_directories(hexenglish_v82 PRIVATE ${SOURCE_DIR}/include)
target_link_libraries(hexenglish_v82 PRIVATE -Wl,--start-group ${BINARY_DIR}/src/libtranscribe.a
    ${BINARY_DIR}/ggml/src/libggml.a ${BINARY_DIR}/ggml/src/libggml-cpu.a
    ${BINARY_DIR}/ggml/src/libggml-base.a -Wl,--end-group android log)
target_link_options(hexenglish_v82 PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL)
add_custom_command(TARGET hexenglish_v82 POST_BUILD VERBATIM
    COMMAND ${CMAKE_COMMAND} -DNM=${CMAKE_NM} -DLIB=$<TARGET_FILE:hexenglish_v82> -P ${CMAKE_CURRENT_LIST_DIR}/check-imports.cmake)

# Telegram TinyASR (dkaraush/tinyasr, Apache-2.0) in a library of its own, libhextinyasr.so,
# loaded on demand only where SpeechModel routes a dictation to it. It is Rust with a C API and
# no dependencies, so cargo builds it offline once the sources are fetched (fetch-tinyasr.cmake,
# sparse clone at the pinned commit because the repo tarball carries 1.3 GB of model files).
# Building it keeps this library's own rules: the import check below, and path prefixes remapped
# so no local path reaches the shipped .so. Only arm64-v8a is built (the app's one ABI): a cargo
# toolchain (with the aarch64-linux-android target) is required, loudly, where cargo is absent.
if(NOT ANDROID_ABI STREQUAL "arm64-v8a")
    message(FATAL_ERROR "libhextinyasr is built for arm64-v8a only (ANDROID_ABI=${ANDROID_ABI})")
endif()
find_program(CARGO_EXECUTABLE cargo REQUIRED)
# rustc links through the NDK's prefixed clang for this ABI and the app's API level: the plain
# compiler name CMake records would link for the host instead. The highest prefixed clang beside
# it is at least the app's level (the toolchain only ships those up to the platform it picked).
get_filename_component(TINYASR_NDK_BIN ${CMAKE_C_COMPILER} DIRECTORY)
file(GLOB TINYASR_CLANGS ${TINYASR_NDK_BIN}/aarch64-linux-android*-clang)
if(TINYASR_CLANGS)
    list(GET TINYASR_CLANGS -1 TINYASR_LINKER)
else()
    set(TINYASR_LINKER ${CMAKE_C_COMPILER})
endif()
set(TINYASR_SOURCE_DIR ${CMAKE_CURRENT_BINARY_DIR}/tinyasr-src)
set(TINYASR_BINARY_DIR ${CMAKE_CURRENT_BINARY_DIR}/tinyasr-build)
ExternalProject_Add(tinyasr_rs
    SOURCE_DIR ${TINYASR_SOURCE_DIR}
    BINARY_DIR ${TINYASR_BINARY_DIR}
    DOWNLOAD_COMMAND ${CMAKE_COMMAND} -DSRC=${TINYASR_SOURCE_DIR} -P ${CMAKE_CURRENT_LIST_DIR}/fetch-tinyasr.cmake
    CONFIGURE_COMMAND ""
    BUILD_COMMAND ${CMAKE_COMMAND} -E env
        CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER=${TINYASR_LINKER}
        CARGO_NET_OFFLINE=true
        "RUSTFLAGS=--remap-path-prefix=${TINYASR_SOURCE_DIR}=. --remap-path-prefix=${TINYASR_BINARY_DIR}=."
        ${CARGO_EXECUTABLE} build --release --target aarch64-linux-android --features c-api
        --manifest-path ${TINYASR_SOURCE_DIR}/Cargo.toml --target-dir ${TINYASR_BINARY_DIR}/target
    INSTALL_COMMAND ""
    BUILD_BYPRODUCTS ${TINYASR_BINARY_DIR}/target/aarch64-linux-android/release/libtinyasr.a)
add_library(hextinyasr SHARED hextinyasr.cpp)
add_dependencies(hextinyasr tinyasr_rs)
target_compile_features(hextinyasr PRIVATE cxx_std_17)
target_include_directories(hextinyasr PRIVATE ${TINYASR_SOURCE_DIR}/include)
target_link_libraries(hextinyasr PRIVATE ${TINYASR_BINARY_DIR}/target/aarch64-linux-android/release/libtinyasr.a android log)
# --wrap=prctl sends rustc std's thread-naming call to hextinyasr.cpp's shim (success for
# PR_SET_NAME, refused otherwise), so this library imports no prctl; see the shim there.
target_link_options(hextinyasr PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,--wrap=prctl)
add_custom_command(TARGET hextinyasr POST_BUILD VERBATIM
    COMMAND ${CMAKE_COMMAND} -DNM=${CMAKE_NM} -DLIB=$<TARGET_FILE:hextinyasr> -P ${CMAKE_CURRENT_LIST_DIR}/check-imports.cmake)
