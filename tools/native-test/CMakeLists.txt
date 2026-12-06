# Host (Linux) build of the native pyramid builder, for tests.
#   cmake -S tools/native-test -B build-host [-DSANITIZE=ON] && cmake --build build-host
cmake_minimum_required(VERSION 3.16)
project(dztest C)
include(ExternalProject)

set(CPP ${CMAKE_CURRENT_SOURCE_DIR}/../../app/src/main/cpp)
set(JPEG_PREFIX ${CMAKE_CURRENT_BINARY_DIR}/libjpeg-turbo)
ExternalProject_Add(libjpeg_turbo
    SOURCE_DIR ${CPP}/libjpeg-turbo
    PREFIX ${JPEG_PREFIX}
    INSTALL_DIR ${JPEG_PREFIX}/install
    CMAKE_ARGS
        -DCMAKE_BUILD_TYPE=Release
        -DCMAKE_POSITION_INDEPENDENT_CODE=ON
        -DCMAKE_INSTALL_PREFIX=<INSTALL_DIR>
        -DCMAKE_INSTALL_LIBDIR=lib
        -DENABLE_SHARED=OFF
        -DWITH_TURBOJPEG=OFF
        -DWITH_TOOLS=OFF
        -DWITH_TESTS=OFF
    BUILD_BYPRODUCTS ${JPEG_PREFIX}/install/lib/libjpeg.a
)
add_library(jpeg_static STATIC IMPORTED)
set_target_properties(jpeg_static PROPERTIES IMPORTED_LOCATION ${JPEG_PREFIX}/install/lib/libjpeg.a)
add_dependencies(jpeg_static libjpeg_turbo)

find_package(ZLIB REQUIRED)
find_package(Threads REQUIRED)

add_executable(dztest dztest.c ${CPP}/builder.c ${CPP}/reader.c ${CPP}/jpeg_src.c ${CPP}/png_src.c ${CPP}/encode.c ${CPP}/exif.c)
add_dependencies(dztest libjpeg_turbo)
target_include_directories(dztest PRIVATE ${CPP} ${JPEG_PREFIX}/install/include)
target_compile_options(dztest PRIVATE -O2 -g -Wall -Wextra)
option(SANITIZE "Build with ASan and UBSan" OFF)
if(SANITIZE)
    target_compile_options(dztest PRIVATE -fsanitize=address,undefined -fno-omit-frame-pointer)
    target_link_options(dztest PRIVATE -fsanitize=address,undefined)
endif()
target_link_libraries(dztest jpeg_static ZLIB::ZLIB Threads::Threads)
