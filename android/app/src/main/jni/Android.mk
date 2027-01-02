LOCAL_PATH := $(call my-dir)
include $(CLEAR_VARS)
WIRE := ../../../../../vault/bridges/ios/PulseBridgeKit/Sources/CanonicalWire
LOCAL_MODULE := canonicalwire
LOCAL_SRC_FILES := bridge.c $(WIRE)/scan.c
LOCAL_C_INCLUDES := $(LOCAL_PATH)/$(WIRE)/include
LOCAL_CFLAGS := -std=c11 -Wall -Werror
include $(BUILD_SHARED_LIBRARY)
