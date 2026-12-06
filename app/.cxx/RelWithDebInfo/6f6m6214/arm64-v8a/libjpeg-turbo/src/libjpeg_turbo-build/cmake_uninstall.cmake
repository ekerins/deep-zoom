# This code is from the CMake FAQ

if (NOT EXISTS "/home/claude/deep-zoom/app/.cxx/RelWithDebInfo/6f6m6214/arm64-v8a/libjpeg-turbo/src/libjpeg_turbo-build/install_manifest.txt")
  message(FATAL_ERROR "Cannot find install manifest: \"/home/claude/deep-zoom/app/.cxx/RelWithDebInfo/6f6m6214/arm64-v8a/libjpeg-turbo/src/libjpeg_turbo-build/install_manifest.txt\"")
endif(NOT EXISTS "/home/claude/deep-zoom/app/.cxx/RelWithDebInfo/6f6m6214/arm64-v8a/libjpeg-turbo/src/libjpeg_turbo-build/install_manifest.txt")

file(READ "/home/claude/deep-zoom/app/.cxx/RelWithDebInfo/6f6m6214/arm64-v8a/libjpeg-turbo/src/libjpeg_turbo-build/install_manifest.txt" files)
string(REGEX REPLACE "\n" ";" files "${files}")
list(REVERSE files)
foreach (file ${files})
  message(STATUS "Uninstalling \"$ENV{DESTDIR}${file}\"")
    if (EXISTS "$ENV{DESTDIR}${file}")
      execute_process(
        COMMAND "/home/claude/sdk/android/cmake/3.22.1/bin/cmake" -E remove "$ENV{DESTDIR}${file}"
        OUTPUT_VARIABLE rm_out
        RESULT_VARIABLE rm_retval
      )
    if(NOT ${rm_retval} EQUAL 0)
      message(FATAL_ERROR "Problem when removing \"$ENV{DESTDIR}${file}\"")
    endif (NOT ${rm_retval} EQUAL 0)
  else (EXISTS "$ENV{DESTDIR}${file}")
    message(STATUS "File \"$ENV{DESTDIR}${file}\" does not exist.")
  endif (EXISTS "$ENV{DESTDIR}${file}")
endforeach(file)
