cmake_minimum_required(VERSION 3.18)
project(duoscreen C)

# The open-source mGBA core is fetched into third_party/mgba by the build workflow.
if(NOT DEFINED MGBA_DIR)
	get_filename_component(MGBA_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/mgba" ABSOLUTE)
endif()

set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(LIBMGBA_ONLY ON CACHE BOOL "" FORCE)
set(BUILD_STATIC ON CACHE BOOL "" FORCE)
set(BUILD_SHARED OFF CACHE BOOL "" FORCE)
foreach(opt BUILD_QT BUILD_SDL BUILD_LIBRETRO BUILD_PERF BUILD_TEST BUILD_SUITE BUILD_CINEMA
		BUILD_HEADLESS BUILD_GL BUILD_GLES2 BUILD_GLES3 BUILD_PYTHON BUILD_EXAMPLE BUILD_ROM_TEST
		USE_FFMPEG USE_ELF USE_LUA USE_DISCORD_RPC USE_SQLITE3 USE_EDITLINE USE_LIBZIP USE_MINIZIP
		USE_EPOXY USE_PNG USE_ZLIB USE_LZMA USE_FREETYPE USE_JSON_C M_CORE_GB
		ENABLE_SCRIPTING ENABLE_DEBUGGERS ENABLE_GDB_STUB)
	set(${opt} OFF CACHE BOOL "" FORCE)
endforeach()

add_subdirectory(${MGBA_DIR} mgba EXCLUDE_FROM_ALL)

if(ANDROID)
	add_library(duoscreen SHARED duo_core.c duo_wide.c duo_jni.c gs_text.c)
else()
	# Host build used only to check the native code compiles.
	find_package(JNI REQUIRED)
	add_library(duoscreen SHARED duo_core.c duo_wide.c duo_jni.c gs_text.c)
	target_include_directories(duoscreen PRIVATE ${JNI_INCLUDE_DIRS})
endif()

# Compile our code with exactly the same feature defines as the core,
# so the mCore struct layout matches.
get_target_property(MGBA_DEFS mgba COMPILE_DEFINITIONS)
target_compile_definitions(duoscreen PRIVATE ${MGBA_DEFS})
target_compile_options(duoscreen PRIVATE -O2)
target_link_libraries(duoscreen mgba)
if(ANDROID)
	target_link_libraries(duoscreen log android)
endif()
