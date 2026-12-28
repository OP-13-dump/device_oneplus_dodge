#
# SPDX-FileCopyrightText: The LineageOS Project
# SPDX-License-Identifier: Apache-2.0
#

# AAPT
PRODUCT_AAPT_CONFIG := normal
PRODUCT_AAPT_PREF_CONFIG := xxxhdpi

# Alert slider
PRODUCT_PACKAGES += \
    KeyHandler \
    DeviceSettings \
    tri-state-key-calibrate

# Audio
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/configs/audio/audio_effects_config.xml:$(TARGET_COPY_OUT_VENDOR)/etc/audio/sku_sun/audio_effects_config.xml \
    $(LOCAL_PATH)/configs/audio/audio_module_config_primary.xml:$(TARGET_COPY_OUT_VENDOR)/etc/audio/audio_module_config_primary.xml \
    $(LOCAL_PATH)/configs/audio/audio_policy_volumes.xml:$(TARGET_COPY_OUT_VENDOR)/etc/audio_policy_volumes.xml \
    $(LOCAL_PATH)/configs/audio/default_volume_tables.xml:$(TARGET_COPY_OUT_VENDOR)/etc/default_volume_tables.xml \
    $(LOCAL_PATH)/configs/media/media_codecs_c2_audio.xml:$(TARGET_COPY_OUT_VENDOR)/etc/media_codecs_c2_audio.xml \
    $(LOCAL_PATH)/configs/audio/vocalprominence-whitelist.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/vocalprominence-whitelist.xml

PRODUCT_PRODUCT_PROPERTIES += \
    audio.spatializer.pose_predictor_type=1 \
    ro.oplus.audio.voice_isolation=true

# Dolby
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/configs/dolby/dax-default.xml:$(TARGET_COPY_OUT_VENDOR)/etc/dolby/dax-default.xml

PRODUCT_VENDOR_PROPERTIES += \
    ro.audio.spatializer_enabled=true \
    ro.audio.spatializer_transaural_enabled_default=false \
    ro.vendor.audio.dolby.dax.support=true \
    ro.vendor.audio.dolby.surround.enable=true

PRODUCT_SOONG_NAMESPACES += \
    hardware/oplus

# Boot animation
TARGET_SCREEN_HEIGHT := 3168
TARGET_SCREEN_WIDTH := 1440

# Display
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/configs/display/AA569_P_3_A0019_dsc_cmd_mode_panel.json:$(TARGET_COPY_OUT_VENDOR)/etc/display/AA569_P_3_A0019_dsc_cmd_mode_panel.json \
    $(LOCAL_PATH)/configs/display/AA569_P_3_A0019_dsc_cmd_mode_panel.json:$(TARGET_COPY_OUT_VENDOR)/etc/display/AA545_P_3_A0005_dsc_cmd_mode_panel.json \
    $(LOCAL_PATH)/configs/display/displayconfig.xml:$(TARGET_COPY_OUT_VENDOR)/etc/displayconfig/display_id_4630946756802996883.xml

PRODUCT_SYSTEM_PROPERTIES += \
    sys.brightness.disable_gamma_conversion=true

# Fingerprint
TARGET_HAS_UDFPS := true

# Keymint
PRODUCT_PACKAGES += \
    android.hardware.security.keymint3-service.strongbox.nxp \
    android.hardware.weaver-service.nxp

# LiveDisplay
$(call soong_config_set_bool,OPLUS_LINEAGE_LIVEDISPLAY_HAL,ENABLE_AF,true)

# Maintainer
PRODUCT_SYSTEM_DEFAULT_PROPERTIES += \
    ro.lunaris.maintainer=No_Cache

# Overlays
DEVICE_PACKAGE_OVERLAYS += \
    $(LOCAL_PATH)/overlay-lineage

PRODUCT_PACKAGES += \
    EuiccPolicyResTarget \
    FrameworksResTargetEuicc \
    KeyHandlerResTarget \
    OPlusFrameworksResTarget \
    OPlusSettingsProviderResTarget \
    OPlusSettingsResTarget \
    OPlusSystemUIResTarget

# NFC
PRODUCT_PACKAGES += \
    android.hardware.nfc-service.nxp

PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/configs/nfc/libnfc-mtp-SN220.conf_23821:$(TARGET_COPY_OUT_ODM)/etc/libnfc-mtp-SN220.conf_23821 \
    $(LOCAL_PATH)/configs/nfc/libnfc-mtp-SN220.conf_23893:$(TARGET_COPY_OUT_ODM)/etc/libnfc-mtp-SN220.conf_23893 \
    $(LOCAL_PATH)/configs/nfc/libnfc-nci.conf:$(TARGET_COPY_OUT_VENDOR)/etc/libnfc-nci.conf

# PowerShare
PRODUCT_PACKAGES += \
    vendor.lineage.powershare-service.oplus

# Regional properties
REGIONAL_PROP_FILES := $(wildcard $(LOCAL_PATH)/properties/*/*.prop)

PRODUCT_COPY_FILES += $(foreach f,$(REGIONAL_PROP_FILES), \
    $(f):$(TARGET_COPY_OUT_ODM)/etc/$(patsubst $(LOCAL_PATH)/properties/%,%,$(f)) \
    $(f):$(TARGET_COPY_OUT_RECOVERY)/root/vendor/odm/etc/$(patsubst $(LOCAL_PATH)/properties/%,%,$(f)))

# SecureElement
PRODUCT_PACKAGES += \
    SecureElementResTarget_Vendor

PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/configs/permissions/com.android.se.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/com.android.se.xml

PRODUCT_COPY_FILES += \
    frameworks/native/data/etc/android.hardware.se.omapi.ese.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.se.omapi.ese.xml \
    frameworks/native/data/etc/android.hardware.se.omapi.uicc.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.se.omapi.uicc.xml \

# Sensors
$(call soong_config_set_bool,OPLUS_SENSORS,ENABLE_FUSIONLIGHT,true)
$(call soong_config_set,oplus_sensors,fusionlight_frame_sync,true)
$(call soong_config_set,oplus_sensors,stock_brightness_lux,true)
PRODUCT_PACKAGES += \
    OplusBrightnessBridge

# SurfaceFlinger Refresh Rate
$(call soong_config_set,surfaceflinger,frame_rate_category_high,120)
$(call soong_config_set,surfaceflinger,frame_rate_category_min,60)

# RemovePackages
 PRODUCT_PACKAGES += \
     RemovePackagesDodge

# Soong namespaces
PRODUCT_SOONG_NAMESPACES += \
    $(LOCAL_PATH)

# Telephony
PRODUCT_PACKAGES += \
    OplusEsimSwitcher \
    OplusEuicc

PRODUCT_COPY_FILES += \
    frameworks/native/data/etc/android.hardware.telephony.euicc.xml:$(TARGET_COPY_OUT_PRODUCT)/etc/permissions/android.hardware.telephony.euicc.xml

# Touch features
$(call soong_config_set_bool,OPLUS_LINEAGE_TOUCH_HAL,ENABLE_GM,true)
$(call soong_config_set,OPLUS_LINEAGE_TOUCH_HAL,HTPR_ENABLE_NODE,REPORT_RATE_NODE)
$(call soong_config_set,OPLUS_LINEAGE_TOUCH_HAL,HTPR_ENABLE_VALUE,6)

# Vibrator
PRODUCT_PACKAGES += \
    vendor.qti.hardware.vibrator.service.oplus_sm8750

PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/configs/vibrator/excluded-input-devices.xml:$(TARGET_COPY_OUT_VENDOR)/etc/excluded-input-devices.xml \
    $(LOCAL_PATH)/configs/vibrator/haptic_feedback_customization.xml:$(TARGET_COPY_OUT_VENDOR)/etc/haptic_feedback_customization.xml

# Vibrator (O-Haptics)
# sm8750-common QTI HAL + dodge effect lib, which plays the stock OOS waveforms
# from /odm/etc/vibrator. Set from DeviceSettings > O-Haptics:
#   persist.sys.haptic_profile         crisp (default, stock def_style) | gentle (soft_style) | richtap
#   persist.sys.haptic_touch_strength  800..2400, default 2000 (touch haptics)
#   persist.sys.haptic_vib_strength    700..2400, default 2400 (calls, notifications, alarms)
# haptic_feedback_customization.xml maps HapticFeedbackConstants to the stock waveforms.
$(call soong_config_set,qti_vibrator,effect_lib,libqtivibratoreffect.oplus.dodge)

PRODUCT_PACKAGES += \
    libqtivibratoreffect.oplus.dodge

PRODUCT_PRODUCT_PROPERTIES += \
    persist.sys.haptic_profile=crisp

# Keep a few forked app processes ready for cold starts
PRODUCT_PRODUCT_PROPERTIES += \
    dalvik.vm.usap_pool_enabled=true

# Sensors
# sensors.oplus and sensors.udfps are both listed in hals.conf. sensors.udfps
# carries the UDFPS doze sensor and the single tap sensor: synaptics_hbp
# reports firmware single taps on single_tap_pressed.
PRODUCT_PACKAGES += \
    sensors.oplus \
    sensors.udfps

# The touch SPI bus number depends on probe order (spi0/spi1), so go through
# the stable platform bus link.
$(call soong_config_set,oplus_sensors,single_tap_path,/sys/bus/platform/devices/synaptics_tcm_hbp.0/single_tap_pressed)

# Inherit from the common OEM chipset makefile.
$(call inherit-product, device/oneplus/sm8750-common/common.mk)

# Dolby. Must stay below the common inherit, which assigns DEVICE_MANIFEST_FILE
# with := and would otherwise drop the VINTF fragments dolby.mk appends.
$(call inherit-product, hardware/dolby/dolby.mk)

# Dalvik: 16GB. Must follow the common inherit; ?= props are last-wins.
$(call inherit-product, frameworks/native/build/phone-xhdpi-16384-dalvik-heap.mk)

# Real-time 1080p120: override the stock odm camera feature blob.
# This has to be declared *before* inheriting dodge-vendor.mk. inherit-product
# only appends an @inherit: marker that gets expanded after this file is parsed,
# so a filter-out here never sees (let alone removes) the vendor entries.
# Duplicate PRODUCT_COPY_FILES destinations are resolved first-one-wins, so
# listing ours ahead of the inherit is what actually makes the override stick.
#
# oplus_camera_config is deliberately NOT copied here any more. extract-files.py
# now decrypts it and sets the 120fps vendor tags directly on the vendor blob,
# and because this list wins first-one-wins, a static copy here would silently
# override those values with the older, narrower ones (main.only.support=1,
# zoom.range 1,3.5, max.zoom.list 1,2.9,10) and undo the patch.
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/camera/camera_unit_feature_config.protobuf:$(TARGET_COPY_OUT_ODM)/etc/camera/config/camera_unit_feature_config.protobuf

# Inherit from the proprietary files makefile.
$(call inherit-product, vendor/oneplus/dodge/dodge-vendor.mk)

# Camera
$(call inherit-product-if-exists, vendor/oplus/camera/opluscamera.mk)
