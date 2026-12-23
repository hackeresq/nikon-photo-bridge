/*
 * Android's iconv under the name libgphoto2 asks for.
 *
 * Cameras send text as UCS-2. Android only knows its superset, UTF-16.
 */
#ifndef PHOTOBRIDGE_ICONV_H
#define PHOTOBRIDGE_ICONV_H

#include_next <iconv.h>
#include <string.h>

static inline const char *photobridge_encoding (const char *name)
{
	if (strcmp (name, "UCS-2LE") == 0) return "UTF-16LE";
	if (strcmp (name, "UCS-2BE") == 0) return "UTF-16BE";
	return name;
}

static inline iconv_t photobridge_iconv_open (const char *to, const char *from)
{
	return iconv_open (photobridge_encoding (to), photobridge_encoding (from));
}

#define iconv_open photobridge_iconv_open

#endif
