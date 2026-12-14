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
