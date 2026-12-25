#ifndef PHOTOBRIDGE_CAMERA_FILES_H
#define PHOTOBRIDGE_CAMERA_FILES_H

#include <stddef.h>
#include <stdint.h>
#include <gphoto2/gphoto2.h>

/* Call once a camera is connected. libgphoto2 2.5.34 closes a third socket that only Fuji cameras have
 * when it disconnects. For others its number is 0 instead of "none", so it would close whatever
 * file or connection of this app has that number, and Android ends apps that do so. */
void photobridge_mark_unused_socket (Camera *camera);

/* Stands for every card in the camera. */
#define PHOTOBRIDGE_ALL_CARDS 0xffffffff

/* Lists the numbers of the cards in the camera. Free cards afterwards. */
int photobridge_list_cards (Camera *camera, GPContext *context, uint32_t **cards, uint32_t *count);

/* Lists the camera's numbers for everything on a card. Free handles afterwards. An empty list
 * can also mean that the camera did not answer. */
int photobridge_list_files (Camera *camera, GPContext *context, uint32_t card, uint32_t **handles, uint32_t *count);

/* Counts everything on the camera's cards. */
int photobridge_count_files (Camera *camera, GPContext *context, uint32_t *count);

/* Gives the name of one file, or an empty name for a folder, with its size in bytes and when it was
 * taken in seconds since 1970, or 0 if the camera does not say. */
int photobridge_file_details (Camera *camera, GPContext *context, uint32_t handle, char *name, size_t name_size,
	int64_t *taken, int64_t *bytes);

int photobridge_copy_file (Camera *camera, GPContext *context, uint32_t handle, int fd);

#endif
