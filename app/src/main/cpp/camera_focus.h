#ifndef PHOTOBRIDGE_CAMERA_FOCUS_H
#define PHOTOBRIDGE_CAMERA_FOCUS_H

#include <stddef.h>
#include <gphoto2/gphoto2.h>

/*
 * Moves the focus point to a spot in the live view picture. x and y run from 0 to 1,
 * from the top left. Returns a libgphoto2 result; on failure problem explains it.
 */
int photobridge_move_focus_point (Camera *camera, GPContext *context, double x, double y,
	char *problem, size_t problem_size);

#endif
