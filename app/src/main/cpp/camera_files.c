/*
 * Finds and copies files by the camera's own numbers. libgphoto2's public functions work with
 * folders and names, and read the details of every file on the card to find one. This uses its
 * internal functions, which may change between versions: check this file when updating the submodule.
 */
#include "config.h"

#include <stdio.h>
#include <stdlib.h>

#include <gphoto2/gphoto2.h>

#include "camlibs/ptp2/ptp.h"
#include "camlibs/ptp2/ptp-private.h"

#include "camera_files.h"

static PTPParams *
prepare (Camera *camera, GPContext *context)
{
	PTPParams *params = &camera->pl->params;

	((PTPData *)params->data)->context = context;
	return params;
}

void
photobridge_mark_unused_socket (Camera *camera)
{
	if (camera->pl && camera->pl->params.jpgfd == 0)
		camera->pl->params.jpgfd = -1;
}

int
photobridge_list_cards (Camera *camera, GPContext *context, uint32_t **cards, uint32_t *count)
{
	PTPStorageIDs found;
	uint16_t ret = ptp_getstorageids (prepare (camera, context), &found);

	if (ret != PTP_RC_OK)
		return translate_ptp_result (ret);
	*cards = found.val;
	*count = found.len;
	return GP_OK;
}

int
photobridge_list_files (Camera *camera, GPContext *context, uint32_t card, uint32_t **handles, uint32_t *count)
{
	PTPObjectHandles found;
	uint16_t ret = ptp_getobjecthandles (prepare (camera, context), card, 0, 0, &found);

	if (ret != PTP_RC_OK)
		return translate_ptp_result (ret);
	*handles = found.val;
	*count = found.len;
	return GP_OK;
}

int
photobridge_count_files (Camera *camera, GPContext *context, uint32_t *count)
{
	return translate_ptp_result (ptp_getnumobjects (prepare (camera, context), PHOTOBRIDGE_ALL_CARDS, 0, 0, count));
}

int
photobridge_file_details (Camera *camera, GPContext *context, uint32_t handle, char *name, size_t name_size,
	int64_t *taken, int64_t *bytes)
{
	PTPObjectInfo info = { 0 };
	uint16_t ret = ptp_getobjectinfo (prepare (camera, context), handle, &info);

	if (ret != PTP_RC_OK)
		return translate_ptp_result (ret);
	snprintf (name, name_size, "%s",
		info.ObjectFormat == PTP_OFC_Association || !info.Filename ? "" : info.Filename);
	*taken = info.CaptureDate > 0 ? info.CaptureDate : info.ModificationDate > 0 ? info.ModificationDate : 0;
	*bytes = (int64_t)info.ObjectSize;
	ptp_free_objectinfo (&info);
	return GP_OK;
}

int
photobridge_copy_file (Camera *camera, GPContext *context, uint32_t handle, int fd)
{
	uint16_t ret = ptp_getobject_tofd (prepare (camera, context), handle, fd);

	return ret == PTP_RC_OK ? GP_OK : translate_ptp_result (ret);
}
