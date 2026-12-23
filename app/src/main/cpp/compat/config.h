/* Build configuration for libgphoto2 on Android, in place of its generated config.h. */
#ifndef PHOTOBRIDGE_GPHOTO_CONFIG_H
#define PHOTOBRIDGE_GPHOTO_CONFIG_H

#define VERSION "2.5.34"
#define PACKAGE_VERSION VERSION

/* Not real folders: compat/ltdl.h turns these into library names. */
#define IOLIBS "iolibs"
#define CAMLIBS "camlibs"
#define IOLIB_LIST "ptpip"
#define GP_CAMLIB_SET "ptp2"

#define LOCALEDIR ""
#define GETTEXT_PACKAGE_LIBGPHOTO2 "libgphoto2-6"
#define GETTEXT_PACKAGE_LIBGPHOTO2_PORT "libgphoto2_port-12"

#define HAVE_LTDL 1
#define HAVE_REGEX 1
#define HAVE_ICONV 1
#define HAVE_LANGINFO_H 1
#define HAVE_INET_ATON 1
#define HAVE_GMTIME_R 1
#define HAVE_SETENV 1
#define HAVE_VA_COPY 1
#define HAVE_SNPRINTF 1
#define HAVE_LOCALTIME_R 1
#define HAVE_LSTAT 1
#define HAVE_STRNCPY 1
#define HAVE_FCNTL_H 1
#define HAVE_LIMITS_H 1
#define HAVE_UNISTD_H 1
#define HAVE_SYS_PARAM_H 1
#define HAVE_SYS_SELECT_H 1
#define HAVE_SYS_TIME_H 1

#endif
