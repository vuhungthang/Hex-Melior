# Fetches dkaraush/tinyasr at the pinned commit, sources only. The repository's tarball carries
# its 1.3 GB of model files, which this build never uses (models are downloaded on request by the
# app, pinned by size and SHA-256 in TinyAsr.kt), so the clone is partial: no blobs but the ones
# the sparse checkout of src/ and include/ needs. The commit hash is the integrity anchor, as the
# tarballs' URL_HASH is for the libraries above; the checkout is verified against it below.
set(TINYASR_COMMIT "c2e03f26442ab2e4b9e14c3919a85eede2f86d84")
if(NOT DEFINED SRC OR SRC STREQUAL "")
    message(FATAL_ERROR "fetch-tinyasr.cmake needs -DSRC=<destination directory>")
endif()
find_program(GIT_EXECUTABLE git REQUIRED)
if(NOT EXISTS "${SRC}/.git")
    execute_process(COMMAND ${GIT_EXECUTABLE} clone --filter=blob:none --no-checkout --sparse
        https://github.com/dkaraush/tinyasr.git "${SRC}"
        RESULT_VARIABLE result ERROR_VARIABLE error)
    if(NOT result EQUAL 0)
        message(FATAL_ERROR "tinyasr clone failed: ${error}")
    endif()
endif()
execute_process(COMMAND ${GIT_EXECUTABLE} -C "${SRC}" sparse-checkout set src include
    RESULT_VARIABLE result ERROR_VARIABLE error)
if(NOT result EQUAL 0)
    message(FATAL_ERROR "tinyasr sparse-checkout failed: ${error}")
endif()
execute_process(COMMAND ${GIT_EXECUTABLE} -C "${SRC}" checkout --force ${TINYASR_COMMIT}
    RESULT_VARIABLE result ERROR_VARIABLE error)
if(NOT result EQUAL 0)
    message(FATAL_ERROR "tinyasr checkout failed: ${error}")
endif()
execute_process(COMMAND ${GIT_EXECUTABLE} -C "${SRC}" rev-parse HEAD
    OUTPUT_VARIABLE head OUTPUT_STRIP_TRAILING_WHITESPACE RESULT_VARIABLE result ERROR_VARIABLE error)
if(NOT result EQUAL 0 OR NOT head STREQUAL TINYASR_COMMIT)
    message(FATAL_ERROR "tinyasr checkout is ${head}, not the pinned ${TINYASR_COMMIT}")
endif()
# The clone lives under this repository's own Cargo workspace, so cargo would claim the crate
# for it. An empty [workspace] table makes the fetched manifest its own workspace root. This
# edits only the build-directory copy cargo builds, never the pinned tree it was checked out from.
file(READ "${SRC}/Cargo.toml" tinyasr_manifest)
if(NOT tinyasr_manifest MATCHES "\\[workspace\\]")
    file(APPEND "${SRC}/Cargo.toml" "\n[workspace]\n")
endif()
