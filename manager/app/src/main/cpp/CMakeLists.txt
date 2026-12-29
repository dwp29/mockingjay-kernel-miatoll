cmake_minimum_required(VERSION 3.18.1)
project("mockingjay_manager")

add_library(kernelsu
    SHARED
    jni.cc
    ksu.cc
)
target_include_directories(kernelsu PRIVATE .)
find_library(log-lib log)
target_link_libraries(kernelsu ${log-lib})

# Root-invoked SUSFS v2.4.0 CLI helper packaged into nativeLibraryDir/libmjsusfs.so
add_executable(mjsusfs mjsusfs.c)
set_target_properties(mjsusfs PROPERTIES
    OUTPUT_NAME "mjsusfs"
    PREFIX "lib"
    SUFFIX ".so"
)
target_compile_options(mjsusfs PRIVATE -fPIE -Wall -Wextra)
target_link_options(mjsusfs PRIVATE -pie)
