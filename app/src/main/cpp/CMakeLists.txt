cmake_minimum_required(VERSION 3.22.1)
project(localmind_llama LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
# Debug builds of llama.cpp are unusably slow, so always build optimised.
set(CMAKE_BUILD_TYPE Release CACHE STRING "" FORCE)

# --- llama.cpp options: CPU only, static, no tools ---
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_CURL OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL OFF CACHE BOOL "" FORCE)

# Phones with Cortex-A7xx/X cores (Dimensity 8x00, Snapdragon 8 series) support dotprod + i8mm,
# which make 2-4 bit matrix maths much faster. Change this if an older phone crashes at load.
set(LOCALMIND_ARM_ARCH "armv8.2-a+dotprod+i8mm" CACHE STRING "")
set(GGML_CPU_ARM_ARCH "${LOCALMIND_ARM_ARCH}" CACHE STRING "" FORCE)
set(CMAKE_C_FLAGS "${CMAKE_C_FLAGS} -march=${LOCALMIND_ARM_ARCH}")
set(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS} -march=${LOCALMIND_ARM_ARCH}")

# Pinned llama.cpp release. Override with -DLLAMA_CPP_TAG=... (gradle property: llamaTag).
set(LLAMA_CPP_TAG "b8646" CACHE STRING "llama.cpp git tag")

include(FetchContent)
FetchContent_Declare(
    llama
    GIT_REPOSITORY https://github.com/ggml-org/llama.cpp.git
    GIT_TAG ${LLAMA_CPP_TAG}
    GIT_SHALLOW TRUE
)
FetchContent_MakeAvailable(llama)

# Route llama.cpp's posix_madvise calls through localmind_madvise (defined in llama_jni.cpp).
target_compile_definitions(llama PRIVATE posix_madvise=localmind_madvise)

add_library(localmind_llama SHARED llama_jni.cpp)
target_link_libraries(localmind_llama PRIVATE llama ggml android log)
target_link_options(localmind_llama PRIVATE -Wl,-z,max-page-size=16384)
