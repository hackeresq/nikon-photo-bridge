cmake_minimum_required(VERSION 3.22.1)
project(photobridge C)

# Builds the unmodified libgphoto2 sources (LGPL 2.1) as separate shared libraries,
# with only the PTP camera driver and the network port driver.

set(GP ${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/libgphoto2)
set(GEN ${CMAKE_CURRENT_BINARY_DIR}/generated)

if(NOT EXISTS ${GP}/libgphoto2/gphoto2-camera.c)
    message(FATAL_ERROR "libgphoto2 is missing. Run: git submodule update --init")
endif()

# libgphoto2's own build fills in this template with Meson.
file(READ ${GP}/libgphoto2/gphoto2-endian.h.in ENDIAN)
string(REPLACE "#mesondefine HAS_NTOHL_ARPA_INET" "#define HAS_NTOHL_ARPA_INET 1" ENDIAN "${ENDIAN}")
string(REPLACE "#mesondefine HAS_BSWAP_32" "#define HAS_BSWAP_32 1" ENDIAN "${ENDIAN}")
string(REGEX REPLACE "#mesondefine ([A-Z0-9_]+)" "/* #undef \\1 */" ENDIAN "${ENDIAN}")
file(GENERATE OUTPUT ${GEN}/libgphoto2/gphoto2-endian.h CONTENT "${ENDIAN}")

add_compile_options(-Wno-unused-parameter -Wno-pointer-sign)
# Newer Android devices use 16 KB memory pages.
add_link_options(-Wl,-z,max-page-size=16384)

add_library(gphoto2_port SHARED
    ${GP}/libgphoto2_port/libgphoto2_port/gphoto2-port-info-list.c
    ${GP}/libgphoto2_port/libgphoto2_port/gphoto2-port-locking.c
    ${GP}/libgphoto2_port/libgphoto2_port/gphoto2-port-log.c
    ${GP}/libgphoto2_port/libgphoto2_port/gphoto2-port-portability.c
    ${GP}/libgphoto2_port/libgphoto2_port/gphoto2-port-result.c
    ${GP}/libgphoto2_port/libgphoto2_port/gphoto2-port-version.c
    ${GP}/libgphoto2_port/libgphoto2_port/gphoto2-port.c)
target_include_directories(gphoto2_port PUBLIC
    ${CMAKE_CURRENT_SOURCE_DIR}/compat ${GEN} ${GP} ${GP}/libgphoto2_port)
target_link_libraries(gphoto2_port PUBLIC dl m)

add_library(gphoto2 SHARED
    ${GP}/libgphoto2/ahd_bayer.c
    ${GP}/libgphoto2/bayer.c
    ${GP}/libgphoto2/exif.c
    ${GP}/libgphoto2/gamma.c
    ${GP}/libgphoto2/gphoto2-abilities-list.c
    ${GP}/libgphoto2/gphoto2-camera.c
    ${GP}/libgphoto2/gphoto2-context.c
    ${GP}/libgphoto2/gphoto2-file.c
    ${GP}/libgphoto2/gphoto2-filesys.c
    ${GP}/libgphoto2/gphoto2-list.c
    ${GP}/libgphoto2/gphoto2-result.c
    ${GP}/libgphoto2/gphoto2-setting.c
    ${GP}/libgphoto2/gphoto2-version.c
    ${GP}/libgphoto2/gphoto2-widget.c
    ${GP}/libgphoto2/jpeg.c)
target_compile_definitions(gphoto2 PRIVATE _GPHOTO2_INTERNAL_CODE)
target_link_libraries(gphoto2 PUBLIC gphoto2_port)

# Loaded by name at run time; see compat/ltdl.h.
add_library(gp_ptpip SHARED ${GP}/libgphoto2_port/ptpip/ptpip.c)
target_link_libraries(gp_ptpip PRIVATE gphoto2_port)

add_library(gp_ptp2 SHARED
    ${GP}/camlibs/ptp2/chdk.c
    ${GP}/camlibs/ptp2/config.c
    ${GP}/camlibs/ptp2/eos-lv-histogram.c
    ${GP}/camlibs/ptp2/fujiptpip.c
    ${GP}/camlibs/ptp2/library.c
    ${GP}/camlibs/ptp2/olympus-wrap.c
    ${GP}/camlibs/ptp2/ptp.c
    ${GP}/camlibs/ptp2/ptpip.c
    ${GP}/camlibs/ptp2/usb.c)
target_link_libraries(gp_ptp2 PRIVATE gphoto2)

add_library(photobridge SHARED camera_jni.c)
target_link_libraries(photobridge PRIVATE gphoto2 log)
