#
# Copyright (C) The LineageOS Project
#
# SPDX-License-Identifier: Apache-2.0
#

LOCAL_PATH := $(call my-dir)

ifeq ($(TARGET_DEVICE),apollow)
define add-vendor-symlink
$(eval _dst := $(TARGET_OUT_VENDOR)/$(2))
$(call symlink-file,$(if $(filter /%,$(1)),$(PRODUCT_OUT)$(1),$(dir $(_dst))$(1)),$(1),$(_dst))
$(eval ALL_DEFAULT_INSTALLED_MODULES += $(_dst))
endef
endif

# Audio
$(call add-vendor-symlink,mt6833/libmtk_drvb.so,lib/libmtk_drvb.so)
$(call add-vendor-symlink,mt6833/libmtk_drvb.so,lib64/libmtk_drvb.so)

# Camera
$(call add-vendor-symlink,mt6833/libnir_neon_driver.so,lib/libnir_neon_driver.so)
$(call add-vendor-symlink,mt6833/libaiselector.so,lib64/libaiselector.so)
$(call add-vendor-symlink,mt6833/libdpframework.so,lib64/libdpframework.so)
$(call add-vendor-symlink,mt6833/libpq_prot.so,lib64/libpq_prot.so)

# Gatekeeper
$(call add-vendor-symlink,libMcGatekeeper.so,lib/hw/gatekeeper.trustonic.so)
$(call add-vendor-symlink,libSoftGatekeeper.so,lib/hw/gatekeeper.default.so)
$(call add-vendor-symlink,libMcGatekeeper.so,lib64/hw/gatekeeper.trustonic.so)
$(call add-vendor-symlink,libSoftGatekeeper.so,lib64/hw/gatekeeper.default.so)

# Graphics
$(call add-vendor-symlink,/vendor/lib/egl/libGLES_mali.so,lib/hw/vulkan.mt6833.so)
$(call add-vendor-symlink,/vendor/lib64/egl/libGLES_mali.so,lib64/hw/vulkan.mt6833.so)
$(call add-vendor-symlink,mt6833/libaiselector.so,lib/libaiselector.so)
$(call add-vendor-symlink,mt6833/libdpframework.so,lib/libdpframework.so)
$(call add-vendor-symlink,mt6833/libpq_prot.so,lib/libpq_prot.so)

# Media
$(call add-vendor-symlink,android.hardware.media.c2@1.2-mediatek-64b,bin/hw/android.hardware.media.c2@1.2-mediatek)

# Neural networks
$(call add-vendor-symlink,mt6833/libnir_neon_driver.so,lib64/libnir_neon_driver.so)

# Trusted Execution Environment (TEE)
$(call add-vendor-symlink,kmsetkey.trustonic.so,lib/hw/kmsetkey.default.so)
$(call add-vendor-symlink,kmsetkey.trustonic.so,lib64/hw/kmsetkey.default.so)

# VNDK
ifeq ($(TARGET_DEVICE),apollow)
LOCAL_PATH := prebuilts/vndk

include $(CLEAR_VARS)
LOCAL_MODULE := libutils-v32
LOCAL_SRC_FILES_arm := v32/arm64/arch-arm-armv8-a/shared/vndk-sp/libutils.so
LOCAL_SRC_FILES_arm64 := v32/arm64/arch-arm64-armv8-a/shared/vndk-sp/libutils.so
LOCAL_MODULE_SUFFIX := .so
LOCAL_MODULE_CLASS := SHARED_LIBRARIES
LOCAL_MODULE_TARGET_ARCH := arm arm64
LOCAL_MULTILIB := both
LOCAL_MODULE_TAGS := optional
LOCAL_CHECK_ELF_FILES := false
LOCAL_VENDOR_MODULE := true
include $(BUILD_PREBUILT)

include $(CLEAR_VARS)
LOCAL_MODULE := libcrypto-v32
LOCAL_MULTILIB := 64
LOCAL_SRC_FILES_arm64 := v32/arm64/arch-arm64-armv8-a/shared/vndk-core/libcrypto.so
LOCAL_MODULE_SUFFIX := .so
LOCAL_MODULE_CLASS := SHARED_LIBRARIES
LOCAL_MODULE_TARGET_ARCH := arm64
LOCAL_MODULE_TAGS := optional
LOCAL_CHECK_ELF_FILES := false
LOCAL_VENDOR_MODULE := true
include $(BUILD_PREBUILT)
endif
