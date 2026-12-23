/*
 * The few libltdl calls libgphoto2 makes, done with dlopen.
 *
 * libgphoto2 normally finds its drivers by listing a folder. Android apps have no such
 * folder because native libraries stay inside the APK, so the drivers are named here.
 */
#ifndef PHOTOBRIDGE_LTDL_H
#define PHOTOBRIDGE_LTDL_H

#include <dlfcn.h>
#include <string.h>

typedef void *lt_dlhandle;
typedef void *lt_ptr;

static inline int lt_dlinit (void) { return 0; }
static inline int lt_dlexit (void) { return 0; }
static inline int lt_dladdsearchdir (const char *dir) { (void)dir; return 0; }

static inline lt_dlhandle lt_dlopenext (const char *name) { return dlopen (name, RTLD_NOW | RTLD_LOCAL); }
static inline int lt_dlclose (lt_dlhandle handle) { return dlclose (handle); }
static inline lt_ptr lt_dlsym (lt_dlhandle handle, const char *name) { return dlsym (handle, name); }

static inline const char *lt_dlerror (void)
{
	const char *error = dlerror ();
	return error ? error : "no error";
}

static inline int lt_dlforeachfile (const char *dir, int (*func) (const char *filename, lt_ptr data), lt_ptr data)
{
	return func (strcmp (dir, "iolibs") == 0 ? "libgp_ptpip.so" : "libgp_ptp2.so", data);
}

#endif
