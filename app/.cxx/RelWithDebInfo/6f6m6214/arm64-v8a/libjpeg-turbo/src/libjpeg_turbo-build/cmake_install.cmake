# Install script for directory: /home/claude/deep-zoom/app/src/main/cpp/libjpeg-turbo

# Set the install prefix
if(NOT DEFINED CMAKE_INSTALL_PREFIX)
  set(CMAKE_INSTALL_PREFIX "/home/claude/deep-zoom/app/.cxx/RelWithDebInfo/6f6m6214/arm64-v8a/libjpeg-turbo/install")
endif()
string(REGEX REPLACE "/$" "" CMAKE_INSTALL_PREFIX "${CMAKE_INSTALL_PREFIX}")

# Set the install configuration name.
if(NOT DEFINED CMAKE_INSTALL_CONFIG_NAME)
  if(BUILD_TYPE)
    string(REGEX REPLACE "^[^A-Za-z0-9_]+" ""
           CMAKE_INSTALL_CONFIG_NAME "${BUILD_TYPE}")
  else()
    set(CMAKE_INSTALL_CONFIG_NAME "Release")
  endif()
  message(STATUS "Install configuration: \"${CMAKE_INSTALL_CONFIG_NAME}\"")
endif()

# Set the component getting installed.
if(NOT CMAKE_INSTALL_COMPONENT)
  if(COMPONENT)
    message(STATUS "Install component: \"${COMPONENT}\"")
    set(CMAKE_INSTALL_COMPONENT "${COMPONENT}")
  else()
    set(CMAKE_INSTALL_COMPONENT)
  endif()
endif()

# Install shared libraries without execute permission?
if(NOT DEFINED CMAKE_INSTALL_SO_NO_EXE)
  set(CMAKE_INSTALL_SO_NO_EXE "1")
endif()

# Is this installation the result of a crosscompile?
if(NOT DEFINED CMAKE_CROSSCOMPILING)
  set(CMAKE_CROSSCOMPILING "TRUE")
endif()

# Set default install directory permissions.
if(NOT DEFINED CMAKE_OBJDUMP)
  set(CMAKE_OBJDUMP "/home/claude/sdk/android/ndk/27.2.12479018/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-objdump")
endif()

if(NOT CMAKE_INSTALL_LOCAL_ONLY)
  # Include the install script for the subdirectory.
  include("/home/claude/deep-zoom/app/.cxx/RelWithDebInfo/6f6m6214/arm64-v8a/libjpeg-turbo/src/libjpeg_turbo-build/simd/cmake_install.cmake")
endif()

if("x${CMAKE_INSTALL_COMPONENT}x" STREQUAL "xlibx" OR NOT CMAKE_INSTALL_COMPONENT)
  file(INSTALL DESTINATION "${CMAKE_INSTALL_PREFIX}/lib" TYPE STATIC_LIBRARY FILES "/home/claude/deep-zoom/app/.cxx/RelWithDebInfo/6f6m6214/arm64-v8a/libjpeg-turbo/src/libjpeg_turbo-build/libjpeg.a")
endif()

if("x${CMAKE_INSTALL_COMPONENT}x" STREQUAL "xdocx" OR NOT CMAKE_INSTALL_COMPONENT)
  file(INSTALL DESTINATION "${CMAKE_INSTALL_PREFIX}/share/doc/libjpeg-turbo" TYPE FILE FILES
    "/home/claude/deep-zoom/app/src/main/cpp/libjpeg-turbo/README.ijg"
    "/home/claude/deep-zoom/app/src/main/cpp/libjpeg-turbo/README.md"
    "/home/claude/deep-zoom/app/src/main/cpp/libjpeg-turbo/src/example.c"
    "/home/claude/deep-zoom/app/src/main/cpp/libjpeg-turbo/doc/libjpeg.txt"
    "/home/claude/deep-zoom/app/src/main/cpp/libjpeg-turbo/doc/structure.txt"
    "/home/claude/deep-zoom/app/src/main/cpp/libjpeg-turbo/doc/usage.txt"
    "/home/claude/deep-zoom/app/src/main/cpp/libjpeg-turbo/doc/wizard.txt"
    "/home/claude/deep-zoom/app/src/main/cpp/libjpeg-turbo/LICENSE.md"
    )
endif()

if("x${CMAKE_INSTALL_COMPONENT}x" STREQUAL "xlibx" OR NOT CMAKE_INSTALL_COMPONENT)
  file(INSTALL DESTINATION "${CMAKE_INSTALL_PREFIX}/lib/pkgconfig" TYPE FILE FILES "/home/claude/deep-zoom/app/.cxx/RelWithDebInfo/6f6m6214/arm64-v8a/libjpeg-turbo/src/libjpeg_turbo-build/pkgscripts/libjpeg.pc")
endif()

if("x${CMAKE_INSTALL_COMPONENT}x" STREQUAL "xlibx" OR NOT CMAKE_INSTALL_COMPONENT)
  file(INSTALL DESTINATION "${CMAKE_INSTALL_PREFIX}/lib/cmake/libjpeg-turbo" TYPE FILE FILES
    "/home/claude/deep-zoom/app/.cxx/RelWithDebInfo/6f6m6214/arm64-v8a/libjpeg-turbo/src/libjpeg_turbo-build/pkgscripts/libjpeg-turboConfig.cmake"
    "/home/claude/deep-zoom/app/.cxx/RelWithDebInfo/6f6m6214/arm64-v8a/libjpeg-turbo/src/libjpeg_turbo-build/pkgscripts/libjpeg-turboConfigVersion.cmake"
    )
endif()

if("x${CMAKE_INSTALL_COMPONENT}x" STREQUAL "xlibx" OR NOT CMAKE_INSTALL_COMPONENT)
  if(EXISTS "$ENV{DESTDIR}${CMAKE_INSTALL_PREFIX}/lib/cmake/libjpeg-turbo/libjpeg-turboTargets.cmake")
    file(DIFFERENT EXPORT_FILE_CHANGED FILES
         "$ENV{DESTDIR}${CMAKE_INSTALL_PREFIX}/lib/cmake/libjpeg-turbo/libjpeg-turboTargets.cmake"
         "/home/claude/deep-zoom/app/.cxx/RelWithDebInfo/6f6m6214/arm64-v8a/libjpeg-turbo/src/libjpeg_turbo-build/CMakeFiles/Export/lib/cmake/libjpeg-turbo/libjpeg-turboTargets.cmake")
    if(EXPORT_FILE_CHANGED)
      file(GLOB OLD_CONFIG_FILES "$ENV{DESTDIR}${CMAKE_INSTALL_PREFIX}/lib/cmake/libjpeg-turbo/libjpeg-turboTargets-*.cmake")
      if(OLD_CONFIG_FILES)
        message(STATUS "Old export file \"$ENV{DESTDIR}${CMAKE_INSTALL_PREFIX}/lib/cmake/libjpeg-turbo/libjpeg-turboTargets.cmake\" will be replaced.  Removing files [${OLD_CONFIG_FILES}].")
        file(REMOVE ${OLD_CONFIG_FILES})
      endif()
    endif()
  endif()
  file(INSTALL DESTINATION "${CMAKE_INSTALL_PREFIX}/lib/cmake/libjpeg-turbo" TYPE FILE FILES "/home/claude/deep-zoom/app/.cxx/RelWithDebInfo/6f6m6214/arm64-v8a/libjpeg-turbo/src/libjpeg_turbo-build/CMakeFiles/Export/lib/cmake/libjpeg-turbo/libjpeg-turboTargets.cmake")
  if("${CMAKE_INSTALL_CONFIG_NAME}" MATCHES "^([Rr][Ee][Ll][Ee][Aa][Ss][Ee])$")
    file(INSTALL DESTINATION "${CMAKE_INSTALL_PREFIX}/lib/cmake/libjpeg-turbo" TYPE FILE FILES "/home/claude/deep-zoom/app/.cxx/RelWithDebInfo/6f6m6214/arm64-v8a/libjpeg-turbo/src/libjpeg_turbo-build/CMakeFiles/Export/lib/cmake/libjpeg-turbo/libjpeg-turboTargets-release.cmake")
  endif()
endif()

if("x${CMAKE_INSTALL_COMPONENT}x" STREQUAL "xincludex" OR NOT CMAKE_INSTALL_COMPONENT)
  file(INSTALL DESTINATION "${CMAKE_INSTALL_PREFIX}/include" TYPE FILE FILES
    "/home/claude/deep-zoom/app/.cxx/RelWithDebInfo/6f6m6214/arm64-v8a/libjpeg-turbo/src/libjpeg_turbo-build/jconfig.h"
    "/home/claude/deep-zoom/app/src/main/cpp/libjpeg-turbo/src/jerror.h"
    "/home/claude/deep-zoom/app/src/main/cpp/libjpeg-turbo/src/jmorecfg.h"
    "/home/claude/deep-zoom/app/src/main/cpp/libjpeg-turbo/src/jpeglib.h"
    )
endif()

if(CMAKE_INSTALL_COMPONENT)
  set(CMAKE_INSTALL_MANIFEST "install_manifest_${CMAKE_INSTALL_COMPONENT}.txt")
else()
  set(CMAKE_INSTALL_MANIFEST "install_manifest.txt")
endif()

string(REPLACE ";" "\n" CMAKE_INSTALL_MANIFEST_CONTENT
       "${CMAKE_INSTALL_MANIFEST_FILES}")
file(WRITE "/home/claude/deep-zoom/app/.cxx/RelWithDebInfo/6f6m6214/arm64-v8a/libjpeg-turbo/src/libjpeg_turbo-build/${CMAKE_INSTALL_MANIFEST}"
     "${CMAKE_INSTALL_MANIFEST_CONTENT}")
