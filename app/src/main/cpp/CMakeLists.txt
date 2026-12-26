cmake_minimum_required(VERSION 3.22)
project(mp3encoder C)

file(GLOB LAME_SOURCES ${CMAKE_CURRENT_SOURCE_DIR}/lame/libmp3lame/*.c)

add_library(mp3encoder SHARED mp3_encoder.c ${LAME_SOURCES})
target_include_directories(mp3encoder PRIVATE lame/include lame/libmp3lame)

# Stands in for the config.h that LAME's configure script would generate.
target_compile_definitions(mp3encoder PRIVATE
        STDC_HEADERS HAVE_STDINT_H HAVE_ERRNO_H HAVE_FCNTL_H HAVE_LIMITS_H
        HAVE_STRCHR HAVE_MEMCPY USE_FAST_LOG
        ieee754_float32_t=float)
target_compile_options(mp3encoder PRIVATE -O3 -ffast-math -fvisibility=hidden -w)
target_link_libraries(mp3encoder PRIVATE m)
