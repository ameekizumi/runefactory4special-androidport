cmake_minimum_required(VERSION 3.20)
project(rf4s C CXX)
set(CMAKE_CXX_STANDARD 20)
set(P "${CMAKE_SOURCE_DIR}/..")
foreach(o TOOLS EXAMPLES DOXYGEN TESTS)
  set(ZYDIS_BUILD_${o} OFF CACHE BOOL "" FORCE)
endforeach()
add_subdirectory(${P}/third_party/zydis zydis)
set(SDL_STATIC OFF CACHE BOOL "" FORCE)
set(SDL_TEST OFF CACHE BOOL "" FORCE)
add_subdirectory(${P}/third_party/sdl2-src/SDL2-2.32.10 sdl2)
# zstd decoder (decompression only) for the SquashFS game image reader
set(ZSTD ${P}/third_party/zstd)
add_library(main SHARED ${P}/recomp/recomp.cpp ${P}/recomp/emit_int.cpp ${P}/recomp/emit_vec.cpp ${P}/runtime/rt_core.cpp ${P}/runtime/rt_crt.cpp
  ${P}/runtime/rt_win.cpp ${P}/runtime/rt_gfx.cpp ${P}/runtime/rt_es.cpp ${P}/runtime/rt_pad.cpp ${P}/runtime/rt_comp.cpp ${P}/runtime/rt_video.cpp ${P}/runtime/rt_cheat.cpp ${P}/runtime/rt_trace.cpp ${P}/runtime/rt_mods.cpp ${P}/runtime/rt_plugin.cpp ${P}/runtime/rt_text.cpp ${P}/runtime/rt_devmenu.cpp
  ${P}/runtime/sqfs.cpp ${P}/runtime/vfs.cpp ${P}/runtime/host_android.cpp
  ${ZSTD}/common/debug.c ${ZSTD}/common/entropy_common.c ${ZSTD}/common/error_private.c ${ZSTD}/common/fse_decompress.c ${ZSTD}/common/xxhash.c ${ZSTD}/common/zstd_common.c
  ${ZSTD}/decompress/huf_decompress.c ${ZSTD}/decompress/zstd_ddict.c ${ZSTD}/decompress/zstd_decompress.c ${ZSTD}/decompress/zstd_decompress_block.c)
target_compile_options(main PRIVATE -O3 -g -fno-strict-aliasing -fno-math-errno -fno-trapping-math -fomit-frame-pointer -fvisibility=hidden -fvisibility-inlines-hidden -flto=thin)
target_compile_definitions(main PRIVATE ZSTD_DISABLE_ASM)  # the x86_64 asm loops of zstd are not part of the sources we ship
target_include_directories(main PRIVATE ${ZSTD})
target_link_libraries(main PRIVATE Zydis SDL2 log android mediandk z)
target_link_options(main PRIVATE -Wl,-z,max-page-size=16384 -flto=thin)
