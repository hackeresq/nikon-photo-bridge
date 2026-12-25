/*
 * Connects the Kotlin class GPhoto to libgphoto2.
 *
 * There is one camera at a time and every call comes from the same thread (see
 * RemoteViewModel), so the state below needs no locking.
 */
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

#include <android/log.h>

#include <gphoto2/gphoto2.h>
#include <gphoto2/gphoto2-port-log.h>
#include <gphoto2/gphoto2-setting.h>

#include "camera_files.h"
#include "camera_focus.h"

#define FN(name) JNICALL Java_com_hackeresq_photobridge_remote_GPhoto_##name
#define MAX_PHOTOS 16

static Camera *camera;
static GPContext *context;
static int error_log_id = -1;

/* The last message libgphoto2 gave for a person to read. */
static char last_error[512];

/* What was exchanged while connecting, kept so a refused connection can be diagnosed. */
static char connect_log[48 * 1024];
static size_t connect_log_length;

static void
on_context_error (GPContext *c, const char *text, void *data)
{
	snprintf (last_error, sizeof (last_error), "%s", text);
	__android_log_write (ANDROID_LOG_ERROR, "gphoto2", text);
}

static void
on_error_log (GPLogLevel level, const char *domain, const char *text, void *data)
{
	__android_log_write (ANDROID_LOG_ERROR, "gphoto2", text);
}

static void
on_connect_log (GPLogLevel level, const char *domain, const char *text, void *data)
{
	size_t room = sizeof (connect_log) - connect_log_length;
	int written = snprintf (connect_log + connect_log_length, room, "%s\n", text);

	if (written > 0)
		connect_log_length += (size_t)written < room ? (size_t)written : room - 1;
}

static void
throw_error (JNIEnv *env, const char *action, int code)
{
	char message[1024];
	jclass type = (*env)->FindClass (env, "com/hackeresq/photobridge/remote/GPhotoException");
	jmethodID constructor;
	jstring text;
	jobject error;

	if (!type)
		return;
	snprintf (message, sizeof (message), "%s: %s", action,
		last_error[0] ? last_error : gp_result_as_string (code));
	last_error[0] = 0;
	constructor = (*env)->GetMethodID (env, type, "<init>", "(Ljava/lang/String;I)V");
	if (!constructor)
		return;
	/* NewStringUTF aborts on malformed text, and some of this comes from the camera. */
	for (char *p = message; *p; p++)
		if ((unsigned char)*p > 126)
			*p = '?';
	text = (*env)->NewStringUTF (env, message);
	if (!text)
		return;
	error = (*env)->NewObject (env, type, constructor, text, (jint)code);
	if (error)
		(*env)->Throw (env, (jthrowable)error);
}

static void
close_camera (void)
{
	if (camera) {
		gp_camera_exit (camera, context);
		gp_camera_unref (camera);
		camera = NULL;
	}
	if (context) {
		gp_context_unref (context);
		context = NULL;
	}
}

static int
set_up_camera (const char *address)
{
	CameraAbilitiesList *models = NULL;
	CameraAbilities abilities;
	GPPortInfoList *ports = NULL;
	GPPortInfo port;
	char path[128];
	int ret, index;

	context = gp_context_new ();
	if (!context)
		return GP_ERROR_NO_MEMORY;
	gp_context_set_error_func (context, on_context_error, NULL);

	if ((ret = gp_camera_new (&camera)) < GP_OK)
		return ret;

	if ((ret = gp_abilities_list_new (&models)) < GP_OK)
		goto out;
	if ((ret = gp_abilities_list_load (models, context)) < GP_OK)
		goto out;
	if ((ret = index = gp_abilities_list_lookup_model (models, "PTP/IP Camera")) < GP_OK)
		goto out;
	if ((ret = gp_abilities_list_get_abilities (models, index, &abilities)) < GP_OK)
		goto out;
	if ((ret = gp_camera_set_abilities (camera, abilities)) < GP_OK)
		goto out;

	snprintf (path, sizeof (path), "ptpip:%s", address);
	if ((ret = gp_port_info_list_new (&ports)) < GP_OK)
		goto out;
	if ((ret = gp_port_info_list_load (ports)) < GP_OK)
		goto out;
	if ((ret = index = gp_port_info_list_lookup_path (ports, path)) < GP_OK)
		goto out;
	if ((ret = gp_port_info_list_get_info (ports, index, &port)) < GP_OK)
		goto out;
	if ((ret = gp_camera_set_port_info (camera, port)) < GP_OK)
		goto out;

	/* Save to the memory card. The default is the camera's memory only, which loses
	 * the photo if the connection drops before it has been copied. */
	gp_setting_set ("ptp2", "capturetarget", "card");

	ret = gp_camera_init (camera, context);
	if (ret >= GP_OK)
		photobridge_mark_unused_socket (camera);
out:
	if (ports)
		gp_port_info_list_free (ports);
	if (models)
		gp_abilities_list_free (models);
	return ret;
}

JNIEXPORT void FN(nativeConnect) (JNIEnv *env, jobject self, jstring jaddress, jstring jhome)
{
	const char *address, *home;
	int ret, connect_id;

	close_camera ();
	last_error[0] = 0;
	connect_log[0] = 0;
	connect_log_length = 0;

	/* libgphoto2 keeps the ID this phone pairs under in its settings file. */
	home = (*env)->GetStringUTFChars (env, jhome, NULL);
	if (!home)
		return;
	setenv ("HOME", home, 1);
	setenv ("XDG_CONFIG_HOME", home, 1);
	(*env)->ReleaseStringUTFChars (env, jhome, home);

	address = (*env)->GetStringUTFChars (env, jaddress, NULL);
	if (!address)
		return;
	connect_id = gp_log_add_func (GP_LOG_DATA, on_connect_log, NULL);
	ret = set_up_camera (address);
	gp_log_remove_func (connect_id);
	(*env)->ReleaseStringUTFChars (env, jaddress, address);

	if (ret < GP_OK) {
		close_camera ();
		throw_error (env, "Could not connect", ret);
		return;
	}

	if (error_log_id < 0)
		error_log_id = gp_log_add_func (GP_LOG_ERROR, on_error_log, NULL);
}

JNIEXPORT void FN(nativeDisconnect) (JNIEnv *env, jobject self)
{
	close_camera ();
}

JNIEXPORT jbyteArray FN(nativeConnectLog) (JNIEnv *env, jobject self)
{
	jbyteArray result = (*env)->NewByteArray (env, (jsize)connect_log_length);

	if (result)
		(*env)->SetByteArrayRegion (env, result, 0, (jsize)connect_log_length, (const jbyte *)connect_log);
	return result;
}

/* Returns one live view frame as a JPEG. */
JNIEXPORT jbyteArray FN(nativePreview) (JNIEnv *env, jobject self)
{
	CameraFile *file = NULL;
	const char *data = NULL;
	unsigned long size = 0;
	jbyteArray result = NULL;
	int ret = camera ? gp_file_new (&file) : GP_ERROR_BAD_PARAMETERS;

	if (ret >= GP_OK)
		ret = gp_camera_capture_preview (camera, file, context);
	if (ret >= GP_OK)
		ret = gp_file_get_data_and_size (file, &data, &size);
	if (ret >= GP_OK && size == 0)
		ret = GP_ERROR_CORRUPTED_DATA;

	if (ret < GP_OK) {
		throw_error (env, "No live view", ret);
	} else {
		result = (*env)->NewByteArray (env, (jsize)size);
		if (result)
			(*env)->SetByteArrayRegion (env, result, 0, (jsize)size, (const jbyte *)data);
	}
	if (file)
		gp_file_free (file);
	return result;
}

static int
drive_autofocus (void)
{
	CameraWidget *widget = NULL;
	int on = 1;
	int ret = gp_camera_get_single_config (camera, "autofocusdrive", &widget, context);

	if (ret >= GP_OK)
		ret = gp_widget_set_value (widget, &on);
	if (ret >= GP_OK)
		ret = gp_camera_set_single_config (camera, "autofocusdrive", widget, context);
	if (widget)
		gp_widget_free (widget);
	return ret;
}

JNIEXPORT void FN(nativeAutofocus) (JNIEnv *env, jobject self)
{
	int ret = camera ? drive_autofocus () : GP_ERROR_BAD_PARAMETERS;

	if (ret < GP_OK)
		throw_error (env, "Could not focus", ret);
}

/* Moves the focus point to x, y (0 to 1 across the live view picture) and focuses there. */
JNIEXPORT void FN(nativeFocusAt) (JNIEnv *env, jobject self, jdouble x, jdouble y)
{
	char problem[sizeof (last_error)] = "";
	int ret = camera
		? photobridge_move_focus_point (camera, context, x, y, problem, sizeof (problem))
		: GP_ERROR_BAD_PARAMETERS;

	if (problem[0])
		snprintf (last_error, sizeof (last_error), "%s", problem);
	if (ret >= GP_OK)
		ret = drive_autofocus ();
	if (ret < GP_OK)
		throw_error (env, "Could not focus there", ret);
}

static long
now_ms (void)
{
	struct timespec t;

	clock_gettime (CLOCK_MONOTONIC, &t);
	return (long)t.tv_sec * 1000 + t.tv_nsec / 1000000;
}

static int
change_setting (const char *name, const void *value)
{
	CameraWidget *widget = NULL;
	int ret = gp_camera_get_single_config (camera, name, &widget, context);

	if (ret >= GP_OK)
		ret = gp_widget_set_value (widget, value);
	/* The control mode always reads as 0, so setting it to 0 would be skipped as no change. */
	if (ret >= GP_OK)
		ret = gp_widget_set_changed (widget, 1);
	if (ret >= GP_OK)
		ret = gp_camera_set_single_config (camera, name, widget, context);
	if (widget)
		gp_widget_free (widget);
	return ret;
}

static int
live_view_is_on (void)
{
	CameraWidget *widget = NULL;
	int on = 1;

	if (gp_camera_get_single_config (camera, "viewfinder", &widget, context) >= GP_OK)
		gp_widget_get_value (widget, &on);
	if (widget)
		gp_widget_free (widget);
	return on;
}

/*
 * Reads a setting. Returns its value, then "1" if it can be changed right now or "0" if not, then
 * every value it can have. Returns null if the camera does not offer the setting.
 */
JNIEXPORT jobjectArray FN(nativeSetting) (JNIEnv *env, jobject self, jstring name)
{
	const char *key = (*env)->GetStringUTFChars (env, name, NULL);
	CameraWidget *widget = NULL;
	CameraWidgetType type;
	const char *value = NULL;
	int readonly = 1, choices = 0;
	jobjectArray result = NULL;

	if (!key)
		return NULL;
	if (camera && gp_camera_get_single_config (camera, key, &widget, context) >= GP_OK && widget
	    && gp_widget_get_type (widget, &type) >= GP_OK && type == GP_WIDGET_RADIO
	    && gp_widget_get_value (widget, &value) >= GP_OK && value) {
		jclass string_type = (*env)->FindClass (env, "java/lang/String");

		gp_widget_get_readonly (widget, &readonly);
		choices = gp_widget_count_choices (widget);
		if (choices < 0)
			choices = 0;
		result = string_type ? (*env)->NewObjectArray (env, choices + 2, string_type, NULL) : NULL;
		for (int i = 0; result && i < choices + 2; i++) {
			const char *text = i == 0 ? value : readonly ? "0" : "1";
			jstring item;

			if (i > 1 && gp_widget_get_choice (widget, i - 2, &text) < GP_OK)
				text = "";
			item = (*env)->NewStringUTF (env, text);
			if (!item) {
				result = NULL;
				break;
			}
			(*env)->SetObjectArrayElement (env, result, i, item);
			(*env)->DeleteLocalRef (env, item);
		}
	}
	if (widget)
		gp_widget_free (widget);
	(*env)->ReleaseStringUTFChars (env, name, key);
	return result;
}

JNIEXPORT void FN(nativeChangeSetting) (JNIEnv *env, jobject self, jstring name, jstring value)
{
	const char *key = (*env)->GetStringUTFChars (env, name, NULL);
	const char *text = key ? (*env)->GetStringUTFChars (env, value, NULL) : NULL;
	int ret = camera && text ? GP_ERROR_CAMERA_BUSY : GP_ERROR_BAD_PARAMETERS;

	/* The camera is busy for a moment after a photo. */
	for (int attempt = 0; attempt < 5 && ret == GP_ERROR_CAMERA_BUSY; attempt++) {
		if (attempt)
			usleep (100 * 1000);
		ret = change_setting (key, text);
	}
	if (text)
		(*env)->ReleaseStringUTFChars (env, value, text);
	if (key)
		(*env)->ReleaseStringUTFChars (env, name, key);
	if (ret < GP_OK)
		throw_error (env, "The camera did not accept that setting", ret);
}

/* How full the camera's battery is in percent, or -1 if it does not say. */
JNIEXPORT jint FN(nativeBattery) (JNIEnv *env, jobject self)
{
	CameraWidget *widget = NULL;
	const char *text = NULL;
	int percent = -1;

	if (camera && gp_camera_get_single_config (camera, "batterylevel", &widget, context) >= GP_OK
	    && gp_widget_get_value (widget, &text) >= GP_OK && text
	    && (sscanf (text, "%d%%", &percent) != 1 || percent < 0 || percent > 100))
		percent = -1;
	if (widget)
		gp_widget_free (widget);
	return percent;
}

/* Ends live view and gives the camera's own buttons back, while staying connected. */
JNIEXPORT void FN(nativeReleaseControls) (JNIEnv *env, jobject self)
{
	int off = 0;
	int ret = camera ? GP_ERROR_CAMERA_BUSY : GP_ERROR_BAD_PARAMETERS;

	/* The camera is busy for a moment after a photo. */
	for (int attempt = 0; attempt < 10 && ret == GP_ERROR_CAMERA_BUSY; attempt++) {
		if (attempt)
			usleep (200 * 1000);
		ret = live_view_is_on () ? change_setting ("viewfinder", &off) : GP_OK;
	}
	if (ret >= GP_OK)
		ret = change_setting ("controlmode", "0");
	if (ret < GP_OK)
		throw_error (env, "Could not release the camera's buttons", ret);
	else
		last_error[0] = 0;
}

/* Asks once whether the camera saved a file. Returns its folder and name, or null if there was none. */
JNIEXPORT jobjectArray FN(nativeNextPhoto) (JNIEnv *env, jobject self)
{
	CameraEventType type = GP_EVENT_UNKNOWN;
	void *data = NULL;
	jobjectArray result = NULL;
	int ret = GP_ERROR_BAD_PARAMETERS;

	/* The camera also reports things like changed settings, one at a time. Skip those. */
	for (int skipped = 0; camera && skipped < 50; skipped++) {
		free (data);
		data = NULL;
		type = GP_EVENT_UNKNOWN;
		ret = gp_camera_wait_for_event (camera, 0, &type, &data, context);
		if (ret < GP_OK || type == GP_EVENT_TIMEOUT || type == GP_EVENT_FILE_ADDED)
			break;
	}

	if (ret < GP_OK) {
		throw_error (env, "Lost track of new photos", ret);
	} else if (type == GP_EVENT_FILE_ADDED && data) {
		const CameraFilePath *photo = data;
		jclass string_type = (*env)->FindClass (env, "java/lang/String");
		jstring folder = string_type ? (*env)->NewStringUTF (env, photo->folder) : NULL;
		jstring name = folder ? (*env)->NewStringUTF (env, photo->name) : NULL;

		result = name ? (*env)->NewObjectArray (env, 2, string_type, NULL) : NULL;
		if (result) {
			(*env)->SetObjectArrayElement (env, result, 0, folder);
			(*env)->SetObjectArrayElement (env, result, 1, name);
		}
	}
	free (data);
	return result;
}

/* Takes a photo. Returns folder, name, folder, name, ... for each file the camera saved. */
JNIEXPORT jobjectArray FN(nativeCapture) (JNIEnv *env, jobject self)
{
	CameraFilePath *photos;
	int count = 0, ret;
	long deadline;
	jclass string_type;
	jobjectArray result;

	if (!camera) {
		throw_error (env, "Could not take the photo", GP_ERROR_BAD_PARAMETERS);
		return NULL;
	}
	photos = calloc (MAX_PHOTOS, sizeof (*photos));
	if (!photos) {
		throw_error (env, "Could not take the photo", GP_ERROR_NO_MEMORY);
		return NULL;
	}
	ret = gp_camera_capture (camera, GP_CAPTURE_IMAGE, &photos[0], context);
	if (ret < GP_OK) {
		free (photos);
		throw_error (env, "Could not take the photo", ret);
		return NULL;
	}
	count = 1;

	/* RAW + JPEG makes two files. The second one is reported as an event. */
	deadline = now_ms () + 1500;
	while (count < MAX_PHOTOS && now_ms () < deadline) {
		CameraEventType type = GP_EVENT_UNKNOWN;
		void *data = NULL;

		if (gp_camera_wait_for_event (camera, 300, &type, &data, context) < GP_OK)
			break;
		if (type == GP_EVENT_FILE_ADDED && data)
			photos[count++] = *(CameraFilePath *)data;
		free (data);
		if (type == GP_EVENT_TIMEOUT)
			break;
	}

	string_type = (*env)->FindClass (env, "java/lang/String");
	result = string_type ? (*env)->NewObjectArray (env, count * 2, string_type, NULL) : NULL;
	for (int i = 0; result && i < count; i++) {
		jstring folder = (*env)->NewStringUTF (env, photos[i].folder);
		jstring name = folder ? (*env)->NewStringUTF (env, photos[i].name) : NULL;

		if (!name) {
			result = NULL;
			break;
		}
		(*env)->SetObjectArrayElement (env, result, i * 2, folder);
		(*env)->SetObjectArrayElement (env, result, i * 2 + 1, name);
		(*env)->DeleteLocalRef (env, folder);
		(*env)->DeleteLocalRef (env, name);
	}
	free (photos);
	return result;
}

/* The numbers of the cards in the camera. */
JNIEXPORT jintArray FN(nativeListCards) (JNIEnv *env, jobject self)
{
	uint32_t *cards = NULL, count = 0;
	jintArray result = NULL;
	int ret = camera ? photobridge_list_cards (camera, context, &cards, &count) : GP_ERROR_BAD_PARAMETERS;

	if (ret < GP_OK) {
		throw_error (env, "Could not list the memory cards", ret);
	} else {
		result = (*env)->NewIntArray (env, (jsize)count);
		if (result && count)
			(*env)->SetIntArrayRegion (env, result, 0, (jsize)count, (const jint *)cards);
	}
	free (cards);
	return result;
}

/* The camera's numbers for everything on a card, or on all of them for -1. */
JNIEXPORT jintArray FN(nativeListFiles) (JNIEnv *env, jobject self, jint card)
{
	uint32_t *handles = NULL, count = 0;
	jintArray result = NULL;
	int ret = camera
		? photobridge_list_files (camera, context, (uint32_t)card, &handles, &count)
		: GP_ERROR_BAD_PARAMETERS;

	if (ret < GP_OK) {
		throw_error (env, "Could not list the photos", ret);
	} else {
		result = (*env)->NewIntArray (env, (jsize)count);
		if (result && count)
			(*env)->SetIntArrayRegion (env, result, 0, (jsize)count, (const jint *)handles);
	}
	free (handles);
	return result;
}

/* How many files and folders are on the camera's cards, or -1 if it does not say. */
JNIEXPORT jint FN(nativeCountFiles) (JNIEnv *env, jobject self)
{
	uint32_t count = 0;

	if (!camera || photobridge_count_files (camera, context, &count) < GP_OK || count > INT32_MAX)
		return -1;
	return (jint)count;
}

/* Returns the name of a file, or an empty one for a folder. Puts when it was taken and its size in details. */
JNIEXPORT jstring FN(nativeFileDetails) (JNIEnv *env, jobject self, jint handle, jlongArray details)
{
	char name[256] = "";
	int64_t taken = 0, bytes = 0;
	jlong values[2];
	int ret = camera
		? photobridge_file_details (camera, context, (uint32_t)handle, name, sizeof (name), &taken, &bytes)
		: GP_ERROR_BAD_PARAMETERS;

	if (ret < GP_OK) {
		throw_error (env, "Could not look up a photo", ret);
		return NULL;
	}
	values[0] = taken;
	values[1] = bytes;
	(*env)->SetLongArrayRegion (env, details, 0, 2, values);
	return (*env)->NewStringUTF (env, name);
}

JNIEXPORT void FN(nativeDownloadFile) (JNIEnv *env, jobject self, jint handle, jstring jtarget)
{
	const char *target = (*env)->GetStringUTFChars (env, jtarget, NULL);
	int fd, ret = GP_ERROR_IO;

	if (!target)
		return;
	fd = open (target, O_CREAT | O_TRUNC | O_WRONLY | O_CLOEXEC, 0600);
	(*env)->ReleaseStringUTFChars (env, jtarget, target);
	if (fd >= 0) {
		ret = camera ? photobridge_copy_file (camera, context, (uint32_t)handle, fd) : GP_ERROR_BAD_PARAMETERS;
		if (close (fd) < 0 && ret >= GP_OK)
			ret = GP_ERROR_IO;
	}
	if (ret < GP_OK)
		throw_error (env, "Could not copy the photo", ret);
}

JNIEXPORT void FN(nativeDownload) (JNIEnv *env, jobject self, jstring jfolder, jstring jname, jstring jtarget)
{
	const char *folder = (*env)->GetStringUTFChars (env, jfolder, NULL);
	const char *name = folder ? (*env)->GetStringUTFChars (env, jname, NULL) : NULL;
	const char *target = name ? (*env)->GetStringUTFChars (env, jtarget, NULL) : NULL;

	if (target) {
		CameraFile *file = NULL;
		int fd = open (target, O_CREAT | O_TRUNC | O_WRONLY | O_CLOEXEC, 0600);
		int ret = fd < 0 ? GP_ERROR_IO : gp_file_new_from_fd (&file, fd);

		if (ret >= GP_OK && !camera)
			ret = GP_ERROR_BAD_PARAMETERS;
		if (ret >= GP_OK)
			ret = gp_camera_file_get (camera, folder, name, GP_FILE_TYPE_NORMAL, file, context);
		if (file)
			gp_file_free (file); /* also closes fd */
		else if (fd >= 0)
			close (fd);
		if (ret < GP_OK)
			throw_error (env, "Could not copy the photo", ret);
	}
	if (target)
		(*env)->ReleaseStringUTFChars (env, jtarget, target);
	if (name)
		(*env)->ReleaseStringUTFChars (env, jname, name);
	if (folder)
		(*env)->ReleaseStringUTFChars (env, jfolder, folder);
}
