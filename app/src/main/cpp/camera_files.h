#ifndef PHOTOBRIDGE_CAMERA_FILES_H
#define PHOTOBRIDGE_CAMERA_FILES_H

#include <stddef.h>
#include <stdint.h>
#include <gphoto2/gphoto2.h>

/* Call once a camera is connected. libgphoto2 2.5.34 closes a third socket that only Fuji cameras have
 * when it disconnects. For others its number is 0 instead of "none", so it would close whatever
 * file or connection of this app has that number, and Android ends apps that do so. */
void photobridge_mark_unused_socket (Camera *camera);

/* Lists the camera's numbers for everything on its cards. Free handles afterwards. An empty list
 * can also mean that the camera did not answer. */
int photobridge_list_files (Camera *camera, GPContext *context, uint32_t **handles, uint32_t *count);

/* Counts everything on the camera's cards. */
int photobridge_count_files (Camera *camera, GPContext *context, uint32_t *count);

/* Gives the name of one file, or an empty name for a folder. */
int photobridge_file_name (Camera *camera, GPContext *context, uint32_t handle, char *name, size_t name_size);

int photobridge_copy_file (Camera *camera, GPContext *context, uint32_t handle, int fd);

#endif
