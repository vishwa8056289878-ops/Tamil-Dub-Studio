cmake_minimum_required(VERSION 3.22.1)
project("tamildub_dsp" LANGUAGES C)

set(CMAKE_C_STANDARD 99)
set(CMAKE_C_STANDARD_REQUIRED ON)

add_library(tamildub_dsp SHARED
    audio_dsp.c
    jni_bridge.c
)

find_library(log-lib log)

target_link_libraries(tamildub_dsp
    m
    ${log-lib}
)

# 16 KB page-size alignment for Android 15+ devices
target_link_options(tamildub_dsp PRIVATE "-Wl,-z,max-page-size=16384")
