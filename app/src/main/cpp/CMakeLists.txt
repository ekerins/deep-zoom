cmake_minimum_required(VERSION 3.22.1)
project(deepzoom C)

include(ExternalProject)

# libjpeg-turbo can't be built with add_subdirectory(), so build it as an
# external project with the same Android toolchain and link the static library.
set(JPEG_PREFIX ${CMAKE_CURRENT_BINARY_DIR}/libjpeg-turbo)
ExternalProject_Add(libjpeg_turbo
    SOURCE_DIR ${CMAKE_CURRENT_SOURCE_DIR}/libjpeg-turbo
    PREFIX ${JPEG_PREFIX}
    INSTALL_DIR ${JPEG_PREFIX}/install
    CMAKE_ARGS
        -DCMAKE_TOOLCHAIN_FILE=${CMAKE_TOOLCHAIN_FILE}
        -DANDROID_ABI=${ANDROID_ABI}
        -DANDROID_PLATFORM=${ANDROID_PLATFORM}
        -DANDROID_ARM_MODE=arm
        -DCMAKE_MAKE_PROGRAM=${CMAKE_MAKE_PROGRAM}
        -DCMAKE_BUILD_TYPE=Release
        -DCMAKE_POSITION_INDEPENDENT_CODE=ON
        -DCMAKE_INSTALL_PREFIX=<INSTALL_DIR>
        -DCMAKE_INSTALL_LIBDIR=lib
        -DENABLE_SHARED=OFF
        -DENABLE_STATIC=ON
        -DWITH_TURBOJPEG=OFF
        -DWITH_TOOLS=OFF
        -DWITH_TESTS=OFF
        -DREQUIRE_SIMD=ON
    BUILD_BYPRODUCTS ${JPEG_PREFIX}/install/lib/libjpeg.a
)

add_library(jpeg_static STATIC IMPORTED)
set_target_properties(jpeg_static PROPERTIES IMPORTED_LOCATION ${JPEG_PREFIX}/install/lib/libjpeg.a)
add_dependencies(jpeg_static libjpeg_turbo)

add_library(deepzoom SHARED
    jni.c
    builder.c
    reader.c
    jpeg_src.c
    png_src.c
    encode.c
    exif.c
)
add_dependencies(deepzoom libjpeg_turbo)
target_include_directories(deepzoom PRIVATE ${JPEG_PREFIX}/install/include)
target_compile_options(deepzoom PRIVATE -O3 -Wall -Wextra)
target_link_libraries(deepzoom jpeg_static z log)
target_link_options(deepzoom PRIVATE "-Wl,-z,max-page-size=16384")
