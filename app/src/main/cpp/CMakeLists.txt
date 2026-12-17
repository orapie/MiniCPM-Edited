cmake_minimum_required(VERSION 3.22.1)

project("minicpm_v_demo" VERSION 1.0.0 LANGUAGES C CXX)

set(MINICPM_N_THREADS 4 CACHE STRING "llama.cpp inference thread count")
set(MINICPM_BATCH_SIZE 512 CACHE STRING "llama.cpp logical and physical batch size")

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED true)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED true)

set(CMAKE_C_FLAGS   "${CMAKE_C_FLAGS}"   CACHE STRING "" FORCE)
set(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS}" CACHE STRING "" FORCE)

# NDK r27 still defaults ELF LOAD segments to 4 KB.  Apply the Android 16 KB
# page-size linker settings before adding llama.cpp so they also propagate to
# every shared library built by its subdirectories (including ggml/Kleidiai).
# These binaries remain compatible with 4 KB devices.
if(ANDROID)
    add_link_options(
        "-Wl,-z,max-page-size=16384"
        "-Wl,-z,common-page-size=16384"
    )
endif()

if(DEFINED ANDROID_ABI)
    message(STATUS "Detected Android ABI: ${ANDROID_ABI}")
    if(ANDROID_ABI STREQUAL "arm64-v8a")
        set(GGML_SYSTEM_ARCH "ARM")
        if(NOT DEFINED GGML_CPU_KLEIDIAI)
            set(GGML_CPU_KLEIDIAI ON)
        endif()
        set(GGML_OPENMP ON)
    elseif(ANDROID_ABI STREQUAL "x86_64")
        set(GGML_SYSTEM_ARCH "x86")
        set(GGML_CPU_KLEIDIAI OFF)
        set(GGML_OPENMP OFF)
    elseif(ANDROID_ABI STREQUAL "x86")
        set(GGML_SYSTEM_ARCH "x86")
        set(GGML_CPU_KLEIDIAI OFF)
        set(GGML_OPENMP OFF)
    else()
        message(WARNING "Unsupported ABI: ${ANDROID_ABI}, defaulting to generic CPU")
        set(GGML_SYSTEM_ARCH "")
        set(GGML_CPU_KLEIDIAI OFF)
        set(GGML_OPENMP OFF)
    endif()
endif()

# llama.cpp-omni is vendored at the repository root so this checkout is self-contained.
# Allow override via -DLLAMA_SRC=... for development against another source tree.
if(NOT DEFINED LLAMA_SRC)
    set(LLAMA_SRC ${CMAKE_CURRENT_LIST_DIR}/../../../../llama.cpp-omni)
endif()
get_filename_component(LLAMA_SRC ${LLAMA_SRC} ABSOLUTE)
if(NOT EXISTS ${LLAMA_SRC}/CMakeLists.txt)
    message(FATAL_ERROR
        "llama.cpp-omni not found at ${LLAMA_SRC}. "
        "Run `git submodule update --init` from the repository root.")
endif()
message(STATUS "Using llama.cpp-omni source at: ${LLAMA_SRC}")

# GGML_ASSERT embeds __FILE__ even in stripped Release libraries. Set these
# before creating any targets so the app, SDK and native dependencies agree.
if(ANDROID)
    get_filename_component(REPO_ROOT "${CMAKE_CURRENT_LIST_DIR}/../../../.." ABSOLUTE)
    add_compile_options(
        "-ffile-prefix-map=${REPO_ROOT}=."
        "-ffile-prefix-map=${LLAMA_SRC}=llama.cpp-omni"
        "-ffile-prefix-map=${CMAKE_BINARY_DIR}=build"
        "-ffile-prefix-map=${CMAKE_ANDROID_NDK}=ndk"
        "-ffile-compilation-dir=."
    )
    if(FETCHCONTENT_SOURCE_DIR_KLEIDIAI_DOWNLOAD)
        add_compile_options("-ffile-prefix-map=${FETCHCONTENT_SOURCE_DIR_KLEIDIAI_DOWNLOAD}=kleidiai")
    endif()
endif()

add_subdirectory(${LLAMA_SRC} ${CMAKE_BINARY_DIR}/build-llama)

# NDK r27 emits OpenMP location strings outside the debug sections and
# ignores prefix maps for them. Keep debug info for all other sources.
if(ANDROID AND GGML_OPENMP)
    set_property(SOURCE
        "${LLAMA_SRC}/ggml/src/ggml-quants.c"
        "${LLAMA_SRC}/ggml/src/ggml-cpu/ggml-cpu.c"
        TARGET_DIRECTORY ggml-base ggml-cpu
        APPEND PROPERTY COMPILE_OPTIONS -g0)
endif()

if(NOT DEFINED LLAMA_INSTALL_VERSION)
    set(LLAMA_INSTALL_VERSION "0.0.0")
endif()

add_library(${CMAKE_PROJECT_NAME} SHARED
        llama_jni.cpp)

# Agent A uses a separately loaded JNI DSO. The source is intentionally the
# same llama bridge with renamed JNI entry points, which isolates its static
# model/context/sampler state from Agent B without model swapping per turn.
add_library(minicpm_attribution SHARED
        attribution_llama_jni.cpp)

target_compile_definitions(${CMAKE_PROJECT_NAME} PRIVATE
        MINICPM_N_THREADS=${MINICPM_N_THREADS}
        MINICPM_BATCH_SIZE=${MINICPM_BATCH_SIZE}
        GGML_SYSTEM_ARCH=${GGML_SYSTEM_ARCH}
        GGML_CPU_KLEIDIAI=$<BOOL:${GGML_CPU_KLEIDIAI}>
        GGML_OPENMP=$<BOOL:${GGML_OPENMP}>
)
target_compile_definitions(minicpm_attribution PRIVATE
        MINICPM_N_THREADS=${MINICPM_N_THREADS}
        MINICPM_BATCH_SIZE=${MINICPM_BATCH_SIZE}
        GGML_SYSTEM_ARCH=${GGML_SYSTEM_ARCH}
        GGML_CPU_KLEIDIAI=$<BOOL:${GGML_CPU_KLEIDIAI}>
        GGML_OPENMP=$<BOOL:${GGML_OPENMP}>
)

target_include_directories(${CMAKE_PROJECT_NAME} PRIVATE
        ${LLAMA_SRC}
        ${LLAMA_SRC}/common
        ${LLAMA_SRC}/include
        ${LLAMA_SRC}/ggml/include
        ${LLAMA_SRC}/ggml/src
        # llama-common/peg-parser pulls in <nlohmann/json_fwd.hpp> via chat.h.
        # The vendored nlohmann headers live under llama.cpp-omni/vendor.
        ${LLAMA_SRC}/vendor)
target_include_directories(minicpm_attribution PRIVATE
        ${LLAMA_SRC}
        ${LLAMA_SRC}/common
        ${LLAMA_SRC}/include
        ${LLAMA_SRC}/ggml/include
        ${LLAMA_SRC}/ggml/src
        ${LLAMA_SRC}/vendor)

target_link_libraries(${CMAKE_PROJECT_NAME}
        llama
        llama-common
        android
        log)
target_link_libraries(minicpm_attribution
        llama
        llama-common
        android
        log)

# Declare OpenMP on the JNI targets so Android Gradle packages it alongside ggml.
if(ANDROID AND OpenMP_omp_LIBRARY)
    target_link_libraries(${CMAKE_PROJECT_NAME} "${OpenMP_omp_LIBRARY}")
    target_link_libraries(minicpm_attribution "${OpenMP_omp_LIBRARY}")
endif()
