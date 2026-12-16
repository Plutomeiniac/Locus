cmake_minimum_required(VERSION 3.31.6)
project(locus LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(LLAMA_SRC ${CMAKE_CURRENT_LIST_DIR}/../../../../third_party/llama.cpp)

# Portable build: every CPU variant is compiled and the best one is chosen at runtime on the device,
# so one APK runs on any arm64 phone (Qualcomm, MediaTek, Exynos, Tensor) without illegal-instruction crashes.
set(BUILD_SHARED_LIBS ON CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL ON CACHE BOOL "" FORCE)
set(GGML_CPU_ALL_VARIANTS ON CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_IS_DEV OFF CACHE BOOL "" FORCE)

if(ANDROID_ABI STREQUAL "arm64-v8a")
    set(GGML_SYSTEM_ARCH "ARM" CACHE STRING "" FORCE)
    set(GGML_CPU_KLEIDIAI ON CACHE BOOL "" FORCE)
    # Optional Adreno GPU backend; only built when OpenCL headers + a link stub are provided (see docs/BUILD.md).
    if(DEFINED LOCUS_OPENCL_SDK AND EXISTS "${LOCUS_OPENCL_SDK}/include/CL/cl.h")
        set(GGML_OPENCL ON CACHE BOOL "" FORCE)
        set(GGML_OPENCL_USE_ADRENO_KERNELS ON CACHE BOOL "" FORCE)
        # The prebuilt Qualcomm binary kernels are downloaded under a separate license; not used.
        set(GGML_OPENCL_USE_ADRENO_BIN_KERNELS OFF CACHE BOOL "" FORCE)
        set(GGML_OPENCL_ADRENO_BIN_KERNELS_FETCH OFF CACHE BOOL "" FORCE)
        set(OpenCL_INCLUDE_DIR "${LOCUS_OPENCL_SDK}/include" CACHE PATH "" FORCE)
        set(OpenCL_LIBRARY "${LOCUS_OPENCL_SDK}/lib/arm64-v8a/libOpenCL.so" CACHE FILEPATH "" FORCE)
        message(STATUS "Locus: building OpenCL (Adreno) backend")
    endif()
elseif(ANDROID_ABI STREQUAL "x86_64")
    set(GGML_SYSTEM_ARCH "x86" CACHE STRING "" FORCE)
    set(GGML_CPU_KLEIDIAI OFF CACHE BOOL "" FORCE)
endif()

add_subdirectory(${LLAMA_SRC} build-llama)

add_library(locus SHARED locus_jni.cpp)
target_include_directories(locus PRIVATE ${LLAMA_SRC}/include ${LLAMA_SRC}/ggml/include)
target_link_libraries(locus llama ggml ggml-base android log dl)
target_link_options(locus PRIVATE "-Wl,-z,max-page-size=16384")
