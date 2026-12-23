/*
 * Nikon wants the focus point in the coordinates of the full size picture. Those are only
 * given in the header in front of each live view frame, which libgphoto2 throws away, so
 * this asks for a frame using libgphoto2's internal functions. They may change between
 * versions: check this file when updating the submodule.
 */
#include "config.h"

#include <stdio.h>
#include <stdlib.h>
#include <unistd.h>

#include <gphoto2/gphoto2.h>

#include "camlibs/ptp2/ptp.h"
#include "camlibs/ptp2/ptp-private.h"

#include "camera_focus.h"

/* The part of the full size picture that live view is showing. */
typedef struct {
	unsigned int width, height;     /* full size picture */
	unsigned int left, top, shown_width, shown_height;
} Area;

static unsigned int
read16 (const unsigned char *data)
{
	return (unsigned int)data[0] << 8 | data[1];
}

/*
 * The header is a list of 16 bit numbers, highest byte first: frame width and height, full
 * width and height, shown width and height, centre of the shown part, then focus details.
 * Returns 0 if the numbers make no sense, meaning this camera has some other header.
 */
static int
read_area_at (const unsigned char *header, unsigned int size, Area *area)
{
	unsigned int frame_width, frame_height, centre_x, centre_y;

	if (size < 16)
		return 0;
	frame_width = read16 (header);
	frame_height = read16 (header + 2);
	area->width = read16 (header + 4);
	area->height = read16 (header + 6);
	area->shown_width = read16 (header + 8);
	area->shown_height = read16 (header + 10);
	centre_x = read16 (header + 12);
	centre_y = read16 (header + 14);

	if (frame_width < 160 || frame_height < 120 || area->width < 1000 || area->height < 600)
		return 0;
	if (area->shown_width < 100 || area->shown_width > area->width ||
	    area->shown_height < 100 || area->shown_height > area->height)
		return 0;
	if (centre_x < area->shown_width / 2 || centre_x + area->shown_width / 2 > area->width ||
	    centre_y < area->shown_height / 2 || centre_y + area->shown_height / 2 > area->height)
		return 0;
	area->left = centre_x - area->shown_width / 2;
	area->top = centre_y - area->shown_height / 2;
	return 1;
}

/* Newer cameras such as the Z5II put two 32 bit sizes, of the header and the JPEG, in front. */
static int
read_area (const unsigned char *data, unsigned int size, Area *area)
{
	return read_area_at (data, size, area) ||
		(size > 8 && read_area_at (data + 8, size - 8, area));
}

static void
describe_header (const unsigned char *data, unsigned int size, char *text, size_t text_size)
{
	int used = snprintf (text, text_size, "The app does not know this camera's live view format yet. Header:");

	for (unsigned int i = 0; i < size && i < 64 && used > 0 && (size_t)used + 4 < text_size; i++)
		used += snprintf (text + used, text_size - (size_t)used, " %02x", data[i]);
}

static uint16_t
get_frame (PTPParams *params, unsigned char **data, unsigned int *size)
{
	uint16_t ret = PTP_RC_DeviceBusy;

	for (int tries = 0; tries < 20 && ret == PTP_RC_DeviceBusy; tries++) {
		if (tries)
			usleep (20 * 1000);
		ret = ptp_nikon_get_liveview_image (params, data, size);
	}
	return ret;
}

int
photobridge_move_focus_point (Camera *camera, GPContext *context, double x, double y,
	char *problem, size_t problem_size)
{
	PTPParams *params = &camera->pl->params;
	unsigned char *data = NULL;
	unsigned int size = 0;
	Area area;
	uint16_t ret;
	int known;

	((PTPData *)params->data)->context = context;

	if (params->deviceinfo.VendorExtensionID != PTP_VENDOR_NIKON ||
	    !ptp_operation_issupported (params, PTP_OC_NIKON_ChangeAfArea)) {
		snprintf (problem, problem_size, "This camera does not allow the focus point to be set remotely");
		return GP_ERROR_NOT_SUPPORTED;
	}

	ret = get_frame (params, &data, &size);
	if (ret == PTP_RC_OK) {
		known = read_area (data, size, &area);
		if (!known)
			describe_header (data, size, problem, problem_size);
		free (data);
		if (!known)
			return GP_ERROR_NOT_SUPPORTED;

		ret = ptp_nikon_changeafarea (params,
			(uint32_t)(area.left + x * (area.shown_width - 1)),
			(uint32_t)(area.top + y * (area.shown_height - 1)));
	}
	for (int tries = 0; ret == PTP_RC_DeviceBusy && tries < 50; tries++) {
		usleep (20 * 1000);
		ret = ptp_nikon_device_ready (params);
	}
	if (ret != PTP_RC_OK) {
		snprintf (problem, problem_size, "Could not move the focus point: %s (0x%04x)",
			ptp_strerror (ret, PTP_VENDOR_NIKON), ret);
		return translate_ptp_result (ret);
	}
	return GP_OK;
}
