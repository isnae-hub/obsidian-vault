LOCAL_PATH := $(call my-dir)
include $(CLEAR_VARS)
LOCAL_MODULE := mp3
LOCAL_SRC_FILES := mp3_jni.c \
  $(patsubst $(LOCAL_PATH)/%,%,$(wildcard $(LOCAL_PATH)/lame/libmp3lame/*.c $(LOCAL_PATH)/lame/mpglib/*.c))
LOCAL_C_INCLUDES := $(LOCAL_PATH) $(LOCAL_PATH)/lame/include $(LOCAL_PATH)/lame/libmp3lame $(LOCAL_PATH)/lame/mpglib
LOCAL_CFLAGS := -DHAVE_CONFIG_H -O3 -ffast-math -fvisibility=hidden -w
LOCAL_LDFLAGS := -Wl,-z,max-page-size=16384
include $(BUILD_SHARED_LIBRARY)
