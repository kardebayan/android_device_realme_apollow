#!/bin/bash
#
# Copyright (C) 2016 The CyanogenMod Project
# Copyright (C) 2017-2020 The LineageOS Project
#
# SPDX-License-Identifier: Apache-2.0
#

set -e

DEVICE=apollow
VENDOR=realme

# Load extract_utils and do some sanity checks
MY_DIR="${BASH_SOURCE%/*}"
if [[ ! -d "${MY_DIR}" ]]; then MY_DIR="${PWD}"; fi

ANDROID_ROOT="${MY_DIR}/../../.."

HELPER="${ANDROID_ROOT}/tools/extract-utils/extract_utils.sh"
if [ ! -f "${HELPER}" ]; then
    echo "Unable to find helper script at ${HELPER}"
    exit 1
fi
source "${HELPER}"

export PATCHELF_VERSION=0_17_2

# Default to sanitizing the vendor folder before extraction
CLEAN_VENDOR=true

KANG=
SECTION=

while [ "${#}" -gt 0 ]; do
    case "${1}" in
        -n | --no-cleanup )
                CLEAN_VENDOR=false
                ;;
        -k | --kang )
                KANG="--kang"
                ;;
        -s | --section )
                SECTION="${2}"; shift
                CLEAN_VENDOR=false
                ;;
        * )
                SRC="${1}"
                ;;
    esac
    shift
done

if [ -z "${SRC}" ]; then
    SRC="adb"
fi

function blob_fixup() {
    case "${1}" in
        odm/lib/libCOppLceTonemapAPI.so|\
        odm/lib/libYTCommon.so|\
        odm/lib64/libCOppLceTonemapAPI.so|\
        odm/lib64/libYTCommon.so|\
        odm/lib64/libcdsprpc.so|\
        vendor/lib64/libcdsprpc.so)
            "${PATCHELF}" --replace-needed "libstdc++.so" "libstdc++_vendor.so" "${2}"
            ;;
        odm/lib*/libAncHumBokeh.so|\
        odm/lib*/libAncHumBokehPost.so|\
        odm/lib*/libAncHumVideoBase.so|\
        odm/lib*/libAncHumVideoBasePost.so)
            "${PATCHELF_0_17_2}" --clear-symbol-version "AHardwareBuffer_allocate" "${2}"
            "${PATCHELF_0_17_2}" --clear-symbol-version "AHardwareBuffer_lock" "${2}"
            "${PATCHELF_0_17_2}" --clear-symbol-version "AHardwareBuffer_release" "${2}"
            "${PATCHELF_0_17_2}" --clear-symbol-version "AHardwareBuffer_unlock" "${2}"
            ;;
        odm/etc/init/vendor.oplus.hardware.cryptoeng@1.0-service_FDE.rc)
            sed -i '/^\s*mkdir \/data\/vendor_de 0770 system system$/d' "${2}"
            ;;
        odm/bin/hw/vendor.oplus.hardware.biometrics.face@1.0-service)
            "${PATCHELF}" --replace-needed "android.hardware.biometrics.common-V1-ndk_platform.so" "android.hardware.biometrics.common-V1-ndk.so" "${2}"
            "${PATCHELF}" --replace-needed "android.hardware.biometrics.face-V1-ndk_platform.so" "android.hardware.biometrics.face-V1-ndk.so" "${2}"
            ;;
        odm/etc/init/vendor.oplus.hardware.biometrics.face@1.0-service.rc)
            sed -i '/^\s*mkdir \/data\/vendor_de 0770 system system$/d' "${2}"
            ;;
        odm/etc/init/vendor.oplus.hardware.biometrics.fingerprint@2.1-service.rc)
            sed -i '/^service oplus_fingerprints_sh/,/^\s*oneshot/d' "${2}"
            ;;
        odm/etc/init/subsys_daemon.rc)
            sed -i 's/ vendor_qti_diag$//' "${2}"
            ;;
        vendor/bin/factory)
            "${PATCHELF}" --replace-needed "android.hardware.light-V1-ndk_platform.so" "android.hardware.light-V1-ndk.so" "${2}"
            ;;
        vendor/bin/hw/android.hardware.lights-service.mediatek)
            "${PATCHELF}" --replace-needed "android.hardware.light-V1-ndk_platform.so" "android.hardware.light-V1-ndk.so" "${2}"
            ;;
        vendor/bin/hw/android.hardware.media.c2@1.2-mediatek-64b)
            "${PATCHELF}" --replace-needed "libavservices_minijail_vendor.so" "libavservices_minijail.so" "${2}"
            "${PATCHELF}" --replace-needed "libcodec2_hidl@1.0.so" "libcodec2_hidl@1.0-v31.so" "${2}"
            "${PATCHELF}" --replace-needed "libcodec2_hidl@1.1.so" "libcodec2_hidl@1.1-v31.so" "${2}"
            "${PATCHELF}" --replace-needed "libcodec2_hidl@1.2.so" "libcodec2_hidl@1.2-v31.so" "${2}"
            "${PATCHELF}" --replace-needed "libcodec2_vndk.so" "libcodec2_vndk-v31.so" "${2}"
            ;;
        vendor/lib64/hw/sensors.mt6833.so)
            "${PATCHELF}" --replace-needed "libstagefright_foundation.so" "libstagefright_foundation-v33.so" "${2}"
            ;;
        vendor/bin/hw/android.hardware.vibrator-service.mediatek)
            "${PATCHELF}" --replace-needed "android.hardware.vibrator-V2-ndk_platform.so" "android.hardware.vibrator-V2-ndk.so" "${2}"
            ;;
        vendor/bin/hw/vendor.mediatek.hardware.mtkpower@1.0-service|vendor/lib64/android.hardware.power-service-mediatek.so)
            "${PATCHELF}" --replace-needed "android.hardware.power-V2-ndk_platform.so" "android.hardware.power-V2-ndk.so" "${2}"
            ;;
        vendor/bin/hw/android.hardware.gnss-service.mediatek|vendor/lib64/hw/android.hardware.gnss-impl-mediatek.so)
            "${PATCHELF}" --replace-needed "android.hardware.gnss-V1-ndk_platform.so" "android.hardware.gnss-V1-ndk.so" "${2}"
            ;;
        vendor/bin/mtk_agpsd)
            "${PATCHELF}" --replace-needed "libcrypto.so" "libcrypto-v32.so" "${2}"
            ;;
        vendor/bin/hw/android.hardware.wifi@1.0-service-lazy-mediatek)
            "${PATCHELF}" --replace-needed "libwifi-hal.so" "libwifi-hal-mtk.so" "${2}"
            ;;
        vendor/etc/init/android.hardware.wifi@1.0-service-lazy-mediatek.rc)
            sed -i 's|/vendor/bin/hw/android.hardware.wifi@1.0-service-lazy$|/vendor/bin/hw/android.hardware.wifi@1.0-service-lazy-mediatek|' "${2}"
            ;;
        vendor/etc/vintf/manifest/manifest_media_c2_V1_2_default.xml)
            sed -i 's/1.1/1.2/g' "${2}"
            ;;
        vendor/lib*/hw/vendor.mediatek.hardware.pq@2.15-impl.so)
            "${PATCHELF}" --replace-needed "libutils.so" "libutils-v32.so" "${2}"
            ;;
        vendor/lib64/libmtkcam_stdutils.so|\
        vendor/lib64/hw/android.hardware.camera.provider@2.6-impl-mediatek.so)
            "${PATCHELF}" --replace-needed "libutils.so" "libutils-v32.so" "${2}"
            ;;
        vendor/lib64/libcodec2_hidl@1.0-v31.so)
            "${PATCHELF}" --replace-needed "libstagefright_bufferqueue_helper.so" "libstagefright_bufferqueue_helper-v33.so" "${2}"
            "${PATCHELF}" --replace-needed "libcodec2_hidl_plugin.so" "libcodec2_hidl_plugin-v31.so" "${2}"
            "${PATCHELF}" --replace-needed "libcodec2_vndk.so" "libcodec2_vndk-v31.so" "${2}"
            "${PATCHELF}" --replace-needed "libui.so" "libui-v32.so" "${2}"
            "${PATCHELF}" --add-needed "libbase_shim.so" "${2}"
            ;;
        vendor/lib64/libcodec2_hidl@1.1-v31.so)
            "${PATCHELF}" --replace-needed "libstagefright_bufferqueue_helper.so" "libstagefright_bufferqueue_helper-v33.so" "${2}"
            "${PATCHELF}" --replace-needed "libcodec2_hidl@1.0.so" "libcodec2_hidl@1.0-v31.so" "${2}"
            "${PATCHELF}" --replace-needed "libcodec2_hidl_plugin.so" "libcodec2_hidl_plugin-v31.so" "${2}"
            "${PATCHELF}" --replace-needed "libcodec2_vndk.so" "libcodec2_vndk-v31.so" "${2}"
            "${PATCHELF}" --replace-needed "libui.so" "libui-v32.so" "${2}"
            "${PATCHELF}" --add-needed "libbase_shim.so" "${2}"
            ;;
        vendor/lib64/libcodec2_hidl@1.2-v31.so)
            "${PATCHELF}" --replace-needed "libstagefright_bufferqueue_helper.so" "libstagefright_bufferqueue_helper-v33.so" "${2}"
            "${PATCHELF}" --replace-needed "libcodec2_hidl@1.0.so" "libcodec2_hidl@1.0-v31.so" "${2}"
            "${PATCHELF}" --replace-needed "libcodec2_hidl@1.1.so" "libcodec2_hidl@1.1-v31.so" "${2}"
            "${PATCHELF}" --replace-needed "libcodec2_hidl_plugin.so" "libcodec2_hidl_plugin-v31.so" "${2}"
            "${PATCHELF}" --replace-needed "libcodec2_vndk.so" "libcodec2_vndk-v31.so" "${2}"
            "${PATCHELF}" --replace-needed "libui.so" "libui-v32.so" "${2}"
            "${PATCHELF}" --add-needed "libbase_shim.so" "${2}"
            ;;
        vendor/lib64/libcodec2_hidl_plugin-v31.so)
            "${PATCHELF}" --replace-needed "libcodec2_vndk.so" "libcodec2_vndk-v31.so" "${2}"
            ;;
        vendor/lib64/libcodec2_mtk_c2store.so|vendor/lib64/libcodec2_vpp_qt_plugin.so|vendor/lib64/libcodec2_vpp_rs_plugin.so)
            "${PATCHELF}" --replace-needed "libcodec2_soft_common.so" "libcodec2_soft_common-v31.so" "${2}"
            "${PATCHELF}" --replace-needed "libcodec2_vndk.so" "libcodec2_vndk-v31.so" "${2}"
            "${PATCHELF}" --replace-needed "libstagefright_foundation.so" "libstagefright_foundation-v33.so" "${2}"
            "${PATCHELF}" --replace-needed "libsfplugin_ccodec_utils.so" "libsfplugin_ccodec_utils-v31.so" "${2}"
            ;;
        vendor/lib64/libcodec2_mtk_vdec.so|vendor/lib64/libcodec2_mtk_venc.so)
            "${PATCHELF}" --replace-needed "libcodec2_soft_common.so" "libcodec2_soft_common-v31.so" "${2}"
            "${PATCHELF}" --replace-needed "libcodec2_vndk.so" "libcodec2_vndk-v31.so" "${2}"
            "${PATCHELF}" --replace-needed "libformatter.so" "libformatter_mtk.so" "${2}"
            "${PATCHELF}" --replace-needed "libstagefright_foundation.so" "libstagefright_foundation-v33.so" "${2}"
            "${PATCHELF}" --replace-needed "libsfplugin_ccodec_utils.so" "libsfplugin_ccodec_utils-v31.so" "${2}"
            "${PATCHELF}" --replace-needed "libui.so" "libui-v32.so" "${2}"
            ;;
        vendor/lib64/libcodec2_soft_mtk_alacdec.so|vendor/lib64/libcodec2_soft_mtk_apedec.so|vendor/lib64/libcodec2_soft_mtk_imaadpcmdec.so|vendor/lib64/libcodec2_soft_mtk_mp3dec.so|vendor/lib64/libcodec2_soft_mtk_msadpcmdec.so|vendor/lib64/libcodec2_soft_mtk_wmadec.so)
            "${PATCHELF}" --replace-needed "libcodec2_soft_common.so" "libcodec2_soft_common-v31.so" "${2}"
            "${PATCHELF}" --replace-needed "libcodec2_vndk.so" "libcodec2_vndk-v31.so" "${2}"
            ;;
        vendor/lib64/libcodec2_soft_common-v31.so)
            "${PATCHELF}" --replace-needed "libcodec2_vndk.so" "libcodec2_vndk-v31.so" "${2}"
            "${PATCHELF}" --replace-needed "libstagefright_foundation.so" "libstagefright_foundation-v33.so" "${2}"
            "${PATCHELF}" --replace-needed "libsfplugin_ccodec_utils.so" "libsfplugin_ccodec_utils-v31.so" "${2}"
            ;;
        vendor/lib64/libcodec2_vndk-v31.so)
            "${PATCHELF}" --replace-needed "libui.so" "libui-v32.so" "${2}"
            "${PATCHELF}" --replace-needed "libstagefright_foundation.so" "libstagefright_foundation-v33.so" "${2}"
            ;;
        vendor/lib64/libsfplugin_ccodec_utils-v31.so)
            "${PATCHELF}" --replace-needed "libcodec2_vndk.so" "libcodec2_vndk-v31.so" "${2}"
            ;;
        vendor/lib*/lib3a.ae.stat.so|\
        vendor/lib*/lib3a.flash.so|\
        vendor/lib*/lib3a.sensors.color.so|\
        vendor/lib*/lib3a.sensors.flicker.so|\
        vendor/lib*/libaaa_ltm.so)
            grep -q "liblog.so" "${2}" || "${PATCHELF}" --add-needed "liblog.so" "${2}"
            ;;
        vendor/lib64/libmnl.so)
            grep -q "libcutils.so" "${2}" || "${PATCHELF}" --add-needed "libcutils.so" "${2}"
            ;;
        odm/bin/hw/vendor.oplus.hardware.charger@1.0-service|\
        vendor/bin/hw/android.hardware.neuralnetworks@1.3-service-mtk-neuron|\
        vendor/lib*/libnvram.so|\
        vendor/lib*/libsysenv.so)
            grep -q "libbase_shim.so" "${2}" || "${PATCHELF}" --add-needed "libbase_shim.so" "${2}"
            ;;
        vendor/lib64/hw/hwcomposer.mt6833.so)
            grep -q "libprocessgroup_shim.so" "${2}" || "${PATCHELF}" --add-needed "libprocessgroup_shim.so" "${2}"
            ;;
        vendor/bin/mnld|\
        vendor/lib*/libaalservice.so|\
        vendor/lib*/libcam.utils.sensorprovider.so|\
        vendor/lib*/liboplus_mtkcam_lightsensorprovider.so)
            "${PATCHELF}" --add-needed "libshim_sensors.so" "${2}"
            ;;
        system/lib64/libsource.so)
            grep -q "libui_shim.so" "${2}" || "${PATCHELF}" --add-needed "libui_shim.so" "${2}"
            ;;
        system/lib64/libimsma.so)
            "${PATCHELF}" --replace-needed "libsink.so" "libsink-mtk.so" "${2}"
            ;;
    esac
}

# Initialize the helper
setup_vendor "${DEVICE}" "${VENDOR}" "${ANDROID_ROOT}" false "${CLEAN_VENDOR}"

extract "${MY_DIR}/proprietary-files.txt" "${SRC}" "${KANG}" --section "${SECTION}"

"${MY_DIR}/setup-makefiles.sh"
