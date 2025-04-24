#
# SPDX-FileCopyrightText: LineageOS
#
# SPDX-License-Identifier: Apache-2.0
#

# Inherit from those products. Most specific first.
$(call inherit-product, $(SRC_TARGET_DIR)/product/core_64_bit.mk)
$(call inherit-product, $(SRC_TARGET_DIR)/product/full_base_telephony.mk)

# Inherit from device makefile.
$(call inherit-product, device/realme/apollow/device.mk)

# Inherit some common lineageOS stuff.
$(call inherit-product, vendor/lineage/config/common_full_phone.mk)

TARGET_BOOT_ANIMATION_RES := 1080

PRODUCT_NAME := lineage_apollow
PRODUCT_DEVICE := apollow
PRODUCT_MANUFACTURER := realme
PRODUCT_BRAND := realme
PRODUCT_MODEL := RMX3381

PRODUCT_GMS_CLIENTID_BASE := android-oppo

PRODUCT_BUILD_PROP_OVERRIDES += \
    BuildDesc="sys_mssi_64_cn_armv82-user 13 TP1A.220905.001 1717491679043 release-keys" \
    BuildFingerprint=realme/RMX3381/RE58A0L1:13/TP1A.220905.001/R.1863996-135f3:user/release-keys \
    SystemModel=RE58A0L1 \
    SystemName=RMX3381 \
    ProductModel=RE58A0L1 \
    DeviceProduct=RMX3381
