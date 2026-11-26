# quickjs-ng как исполняемый файл libqjs.so.
# Используется ТОЛЬКО как запасной путь для скачивания с cookies (клиентам YouTube с авторизацией
# нужен JS-рантайм для расшифровки ссылок). Обычные загрузки идут без него.
cmake_minimum_required(VERSION 3.22.1)
project(qjs_android C)

include(FetchContent)
set(BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(BUILD_CLI ON CACHE BOOL "" FORCE)
set(BUILD_TESTING OFF CACHE BOOL "" FORCE)

FetchContent_Declare(
    quickjs_ng
    GIT_REPOSITORY https://github.com/quickjs-ng/quickjs.git
    GIT_TAG v0.10.1
    GIT_SHALLOW TRUE
)
FetchContent_MakeAvailable(quickjs_ng)

if(TARGET qjs_exe)
    set_target_properties(qjs_exe PROPERTIES
        PREFIX "lib"
        OUTPUT_NAME "qjs"
        SUFFIX ".so"
        RUNTIME_OUTPUT_DIRECTORY "${CMAKE_LIBRARY_OUTPUT_DIRECTORY}")
else()
    message(FATAL_ERROR "quickjs-ng: цель qjs_exe не найдена. См. docs/BUILD.md.")
endif()
