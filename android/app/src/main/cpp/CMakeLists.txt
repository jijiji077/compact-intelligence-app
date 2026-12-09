cmake_minimum_required(VERSION 3.22.1)

project(compact_llm LANGUAGES C CXX)

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED ON)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Save AGP's JNI output directory before llama.cpp sets CMAKE_LIBRARY_OUTPUT_DIRECTORY
set(CI_JNI_OUT_DIR "${CMAKE_LIBRARY_OUTPUT_DIRECTORY}")

# Configure pinned llama.cpp (b10829 / Spark2_5ForCausalLM) for Android ARM64
# Enables dynamic CPU backend variants (armv8.0/8.2 dotprod+fp16/8.6 i8mm/9.0 sve2/9.2 sme) + KleidiAI
set(BUILD_SHARED_LIBS ON CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON ON CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS ON CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER ON CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_UI OFF CACHE BOOL "" FORCE)
set(LLAMA_USE_PREBUILT_UI OFF CACHE BOOL "" FORCE)
set(LLAMA_TOOLS_INSTALL OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL OFF CACHE BOOL "" FORCE)
set(LLAMA_SUBPROCESS OFF CACHE BOOL "" FORCE)

set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL ON CACHE BOOL "" FORCE)
set(GGML_CPU_ALL_VARIANTS ON CACHE BOOL "" FORCE)
set(GGML_CPU_REPACK ON CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)

if(ANDROID_ABI STREQUAL "arm64-v8a")
    set(GGML_CPU_KLEIDIAI ON CACHE BOOL "" FORCE)
else()
    set(GGML_CPU_KLEIDIAI OFF CACHE BOOL "" FORCE)
endif()

set(LLAMA_SRC "${CMAKE_CURRENT_LIST_DIR}/../../../../llama.cpp")
add_subdirectory("${LLAMA_SRC}" build-llama)

foreach(_lib IN LISTS GGML_AVAILABLE_BACKENDS ITEMS ggml ggml-base llama llama-common mtmd llama-server-impl)
    if(TARGET ${_lib})
        set_target_properties(${_lib} PROPERTIES
            LIBRARY_OUTPUT_DIRECTORY "${CI_JNI_OUT_DIR}"
            VERSION ""
            SOVERSION ""
        )
    endif()
endforeach()

add_library(compact_llm SHARED
    compact_llm_jni.cpp
)

if(GGML_AVAILABLE_BACKENDS)
    add_dependencies(compact_llm ${GGML_AVAILABLE_BACKENDS})
endif()

target_include_directories(compact_llm PRIVATE
    "${LLAMA_SRC}/tools/server"
    "${LLAMA_SRC}/common"
    "${LLAMA_SRC}/include"
    "${LLAMA_SRC}/ggml/include"
)

target_link_libraries(compact_llm PRIVATE
    llama-server-impl
    llama
    ggml
    ggml-base
    android
    log
)
