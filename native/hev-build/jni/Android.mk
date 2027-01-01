# SPDX-License-Identifier: GPL-3.0-or-later
# Wrapper Android.mk building hev-socks5-tunnel as a pure C shared library (no upstream hev-jni.c
# JNI_OnLoad collision) with 16 KB ELF page alignment for Android 15 (targetSdk 35).

WRAPPER_DIR := $(call my-dir)
HEV_ROOT := $(WRAPPER_DIR)/../../hev-socks5-tunnel

include $(HEV_ROOT)/third-part/yaml/Android.mk
include $(HEV_ROOT)/third-part/lwip/Android.mk
ENABLE_MEMALLOC_SLICE := 0
include $(HEV_ROOT)/third-part/hev-task-system/Android.mk

LOCAL_PATH := $(HEV_ROOT)
SRCDIR := $(LOCAL_PATH)/src

include $(LOCAL_PATH)/build.mk

# Exclude upstream src/hev-jni.c so libxray_jni.so owns JNI_OnLoad cleanly.
HEV_SRCS_ALL := $(patsubst $(SRCDIR)/%,src/%,$(SRCFILES))
HEV_SRCS := $(filter-out src/hev-jni.c,$(HEV_SRCS_ALL))

include $(CLEAR_VARS)
LOCAL_MODULE := hev_socks5_tunnel
LOCAL_SRC_FILES := $(HEV_SRCS)
LOCAL_C_INCLUDES := \
    $(LOCAL_PATH)/src \
    $(LOCAL_PATH)/src/misc \
    $(LOCAL_PATH)/src/core/include \
    $(LOCAL_PATH)/third-part/yaml/include \
    $(LOCAL_PATH)/third-part/lwip/src/include \
    $(LOCAL_PATH)/third-part/lwip/src/ports/include \
    $(LOCAL_PATH)/third-part/hev-task-system/include
LOCAL_CFLAGS += -O2 -DFD_SET_DEFINED -DSOCKLEN_T_DEFINED -DENABLE_LIBRARY -fno-stack-clash-protection $(VERSION_CFLAGS)
LOCAL_STATIC_LIBRARIES := yaml lwip hev-task-system
LOCAL_LDFLAGS += -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384
include $(BUILD_SHARED_LIBRARY)
