#!/usr/bin/env -S PYTHONPATH=../../../tools/extract-utils:../../../hardware/oplus/extract-utils-ext python3
#
# SPDX-FileCopyrightText: The LineageOS Project
# SPDX-License-Identifier: Apache-2.0
#

import json
import re

from Crypto.Cipher import AES

from extract_utils.fixups_blob import (
    blob_fixup,
    blob_fixups_user_type,
)
from extract_utils.fixups_lib import (
    lib_fixups,
    lib_fixups_user_type,
)
from extract_utils.main import (
    ExtractUtils,
    ExtractUtilsModule,
)
from extract_utils_oplus import (
    add_generated_thermal_engine_config,
)

namespace_imports = [
    'hardware/oplus',
    'hardware/qcom-caf/sm8750',
    'vendor/oneplus/sm8750-common',
    'vendor/qcom/opensource/commonsys-intf/display',
    # libAlgoProcess.so gets a DT_NEEDED on libapsfixup (the APS turbo fix interposer), which is
    # defined in the device/oneplus/dodge namespace -- import it so the blob can resolve it.
    'device/oneplus/dodge',
]


def lib_fixup_odm_suffix(lib: str, *args, **kwargs):
    return f'{lib}_odm'


lib_fixups: lib_fixups_user_type = {
    **lib_fixups,
    'libdolbyottcameracontrol': lib_fixup_odm_suffix,
}

# Oplus camera config decryption & patching
KEY = bytes.fromhex("6f2170406c247525535e4326412a4d28")
MAGIC = b"\x01\x01"
HEADER_LEN = 4
FOOTER_LEN = 4

def decrypt_oplus_config(blob: bytes) -> bytes:
    """Decrypt an encrypted Oplus camera config blob (must start with 01 01)."""
    ct = blob[HEADER_LEN:len(blob) - FOOTER_LEN]
    pt = AES.new(KEY, AES.MODE_ECB).decrypt(ct)
    pad_len = pt[-1]
    if 1 <= pad_len <= 16:
        pt = pt[:-pad_len]
    return pt

def get_plain_config_bytes(file_path: str) -> bytes:
    """
    Read the config file from disk. If it starts with the encryption magic,
    decrypt it; otherwise return the raw bytes (already plaintext).
    """
    with open(file_path, 'rb') as f:
        raw = f.read()
    if raw[:2] == MAGIC:
        return decrypt_oplus_config(raw)
    return raw

def update_vendor_tag(ctx, file, file_path, vendor_tag, new_value, type_str="Byte", count="1"):
    """
    Generic helper: get plaintext config, find or add a vendor tag, set its Value,
    and write back as plaintext JSON.
    """
    plain_bytes = get_plain_config_bytes(file_path)
    config = json.loads(plain_bytes.decode('utf-8'))

    found = False
    for entry in config:
        if entry.get("VendorTag") == vendor_tag:
            entry["Value"] = new_value
            entry["Type"] = type_str
            entry["Count"] = count
            found = True
            break

    if not found:
        config.append({
            "VendorTag": vendor_tag,
            "Type": type_str,
            "Count": count,
            "Value": new_value
        })

    with open(file_path, 'w') as f:
        json.dump(config, f, indent=2, separators=(',', ': '))

# Disable "Liquid Glass" design
def set_cross_window_blur_zero(ctx, file, file_path, *args, **kwargs):
    update_vendor_tag(ctx, file, file_path, "com.oplus.camera.support.cross.window.blur", "0")

# Unlock 120fps
def set_120fps_guide_support(ctx, file, file_path, *args, **kwargs):
    update_vendor_tag(ctx, file, file_path, "com.oplus.feature.120fps.guide.support", "1")

def set_slowvideo_wide_120fps_not_support(ctx, file, file_path, *args, **kwargs):
    update_vendor_tag(ctx, file, file_path, "com.oplus.feature.slowvideo.wide.120fps.not.support", "1")

def set_video_1080p_120fps_support(ctx, file, file_path, *args, **kwargs):
    update_vendor_tag(ctx, file, file_path, "com.oplus.feature.video.1080p.120fps.support", "1")

def set_video_1080p_120fps_zoom_range(ctx, file, file_path, *args, **kwargs):
    update_vendor_tag(ctx, file, file_path, "com.oplus.feature.video.1080p.120fps.zoom.range", "1,20", "Float", "2")

def set_video_1080p120fps_max_zoom_list(ctx, file, file_path, *args, **kwargs):
    update_vendor_tag(ctx, file, file_path, "com.oplus.feature.video.1080p120fps.max.zoom.list", "4,6,18", "Float", "3")

def set_video_120fps_camera_main_only_support(ctx, file, file_path, *args, **kwargs):
    update_vendor_tag(ctx, file, file_path, "com.oplus.feature.video.120fps.camera.main.only.support", "0")

def set_video_4k_120fps_support(ctx, file, file_path, *args, **kwargs):
    update_vendor_tag(ctx, file, file_path, "com.oplus.feature.video.4k.120fps.support", "1")

def set_video_4k_120fps_zoom_range(ctx, file, file_path, *args, **kwargs):
    update_vendor_tag(ctx, file, file_path, "com.oplus.feature.video.4k.120fps.zoom.range", "1,20", "Float", "2")

def set_video_4k120fps_max_zoom_list(ctx, file, file_path, *args, **kwargs):
    update_vendor_tag(ctx, file, file_path, "com.oplus.feature.video.4k120fps.max.zoom.list", "4,6,18", "Float", "3")

def set_video_dv_120fps_support(ctx, file, file_path, *args, **kwargs):
    update_vendor_tag(ctx, file, file_path, "com.oplus.feature.video.dv.120fps.support", "1")

# Super Text is the document/text scan mode. Its Quick JPEG comes out Cb/Cr
# swapped and apsfixup cannot reach that buffer, so hide the mode rather than
# ship it inverted. QR scanning is a separate tag and stays on.
def set_super_text_not_support(ctx, file, file_path, *args, **kwargs):
    for tag in (
        "com.oplus.feature.super.text.support",
        "com.oplus.feature.super.text.support.v2",
        "com.oplus.feature.super.text.two.support",
    ):
        update_vendor_tag(ctx, file, file_path, tag, "0")

# The generated thermal-engine.conf (stock global gears on horae's status model)
# caps the CPUs from 35 C shell temp and only clears below 33 C. Hand-held idle
# already reads ~35 C, which pinned the primes at 1689600 almost permanently.
# Dodge table: from 37 C only the top prime bins (>3513600) are trimmed, since
# they cost the most power for the least speed; the real caps start at 39 C,
# and every step clears 2 C below its own trip. Top levels keep stock's severity.
# (trip mC, clear mC, cpu-cluster0 kHz, cpu-cluster1 kHz, gpu Hz)
NO_LIMIT = 2147483647
DODGE_THERMAL_LEVELS = [
    (37000, 35000, NO_LIMIT, 3513600, NO_LIMIT),
    (39000, 37000, 2745600, 3072000, NO_LIMIT),
    (41000, 39000, 2400000, 2841600, NO_LIMIT),
    (43000, 41000, 2227200, 2246400, NO_LIMIT),
    (45000, 43000, 1996800, 1689600, 832000000),
    (47000, 45000, 1785600, 1401600, 734000000),
    (49000, 47000, 1555200, 1401600, 660000000),
    (51000, 49000, 1363200, 1017600, 607000000),
    (53000, 51000, 1152000, 1017600, 525000000),
    (55000, 53000, 960000, 1017600, 389000000),
]

def retune_thermal_engine_conf(ctx, file, file_path, *args, **kwargs):
    """Replace every monitor section's levels with DODGE_THERMAL_LEVELS."""
    with open(file_path, 'r', encoding='utf-8') as f:
        sections = [s for s in f.read().strip().split('\n\n') if s.strip()]

    out = []
    for section in sections:
        lines = section.strip().split('\n')
        name = lines[0].strip('[]')
        if 'algo_type monitor' not in lines:
            out.append('\n'.join(lines))
            continue
        # The generator splits >12 levels into <sensor>-1, -2...; one is enough.
        if not name.endswith('-0'):
            continue

        actions = next(l for l in lines if l.startswith('actions ')).split()[1]
        if actions != 'cpu-cluster0+cpu-cluster1+gpu':
            raise ValueError(f'{name}: unexpected thermal actions {actions}')

        keep = [l for l in lines if not l.startswith(
            ('thresholds ', 'thresholds_clr ', 'actions ', 'action_info '))]
        keep += [
            'thresholds ' + ' '.join(str(l[0]) for l in DODGE_THERMAL_LEVELS),
            'thresholds_clr ' + ' '.join(str(l[1]) for l in DODGE_THERMAL_LEVELS),
            'actions ' + ' '.join([actions] * len(DODGE_THERMAL_LEVELS)),
            'action_info ' + ' '.join(
                '+'.join(map(str, l[2:])) for l in DODGE_THERMAL_LEVELS),
        ]
        out.append('\n'.join(keep))

    with open(file_path, 'w', encoding='utf-8') as f:
        f.write('\n\n'.join(out) + '\n')

blob_fixups: blob_fixups_user_type = {
    (
        'odm/bin/hw/vendor-oplus-hardware-touch-V2-service',
        'vendor/lib64/libcamxcoreutils.so',
        'vendor/lib64/libcamxods.so',
    ): blob_fixup()
        .replace_needed('libtinyxml2.so', 'libtinyxml2-v34.so'),
    'odm/lib64/libsharebuffer_impl.so': blob_fixup()
        .replace_needed('libutils.so', 'libutils-stock.so')
        .replace_needed('libui.so', 'libui-stock.so'),
    'vendor/lib64/libui-stock.so': blob_fixup()
        .replace_needed('android.hardware.graphics.common-V5-ndk.so', 'android.hardware.graphics.common-V7-ndk.so'),
    'vendor/etc/thermal-engine.conf': blob_fixup()
        .call(retune_thermal_engine_conf, need_tmp_dir=False),
    'odm/etc/resourcemanager.xml': blob_fixup()
        .regex_replace(
            r'(<name>PAL_STREAM_VOIP_TX</name>\s*<policies>\s*<ec_ref>\s*)(?!\s*<disabled_stream>PAL_STREAM_LOW_LATENCY)',
            r'\1<disabled_stream>PAL_STREAM_LOW_LATENCY</disabled_stream>\n                        <disabled_stream>PAL_STREAM_ULTRA_LOW_LATENCY</disabled_stream>\n                        <disabled_stream>PAL_STREAM_VOIP_RX</disabled_stream>\n                        ',
        ),
    'odm/etc/init/init.camera_process.rc': blob_fixup()
        .regex_replace('    delete_recursion', '    #delete_recursion'),
    'odm/firmware/fastchg/23821/charging_hyper_mode_config.txt': blob_fixup()
        .regex_replace(r"(PROJECT:=)23893", r"\g<1>23821"),
    'odm/lib64/soundfx/libOplusSpatializerAidl_DKY.so': blob_fixup()
        .add_needed('libbase.so'),
    'odm/vendor/etc/wifi/WCNSS_qcom_cfg.ini': blob_fixup()
        .regex_replace(
            r'(?m)^gMaxLIModulatedDTIM=6\n(?!gEnableTelescopicDTIM=9\n)',
            r'\g<0>gEnableTelescopicDTIM=9\nenable_teles_dtim_only_on_system_suspend=1\n',
        )
        .regex_replace(
            r'(?m)(?<!dp_enable_flow_balance=1\n)^END$',
            r'epm_enable=1\ndp_enable_load_balance=1\ndp_enable_flow_balance=1\n\g<0>',
        ),
    'odm/firmware/fastchg/battery_damage_config.json': blob_fixup()
        .regex_replace(r'"volt_diff_abnormal_leak": 1', r'"volt_diff_abnormal_leak": 0'),
    'odm/lib64/libAlgoProcess.so': blob_fixup()
        .replace_needed('android.hardware.graphics.common-V5-ndk.so', 'android.hardware.graphics.common-V7-ndk.so')
        # APS turbo soft/GREEN/crash is now fixed at RUNTIME by libapsfixup.so
        # (device/oneplus/dodge/apsfixup), loaded via this DT_NEEDED. Root cause: the port's
        # gralloc/IMapper reports a wrong plane layout for the 4096x3072 P010 capture-output
        # buffer, so the byte-identical ArcSoft/Algo blobs build a garbage chroma plane. The
        # interposer corrects, at runtime: (1) ARC_Turbo_RAW_Process output struct chroma plane
        # ptr = luma + Ysize (was align_up(luma,0) = 4GB), (2) chroma pitch = Y stride (was 0),
        # (3) p010LSB2MSBNeon length so w4*w5*1.5 == buffer (full Y+UV, no overrun). Turbo runs
        # normally -> sharp + correct color.
        .add_needed('libapsfixup.so'),
    (
        'odm/lib64/libAncHumanSegFigureFusion.so',
        'odm/lib64/libEISLive.so',
        'odm/lib64/libHIS.so',
        'odm/lib64/libOPAlgoCamAiBeautyFaceRetouchCn.so',
        'odm/lib64/libOPAlgoCamAiUnifySkin.so',
        'odm/lib64/libOPAlgoCamFaceBeautyCap.so',
    ): blob_fixup()
        .clear_symbol_version('AHardwareBuffer_acquire')
        .clear_symbol_version('AHardwareBuffer_allocate')
        .clear_symbol_version('AHardwareBuffer_describe')
        .clear_symbol_version('AHardwareBuffer_lock')
        .clear_symbol_version('AHardwareBuffer_lockPlanes')
        .clear_symbol_version('AHardwareBuffer_release')
        .clear_symbol_version('AHardwareBuffer_unlock'),
    # TIME-LAPSE / hyperlapse saves solid green. LibEIS reads a bogus pixel format from the
    # buffer handle (often the frame width, e.g. 4096) and passes it to
    # ShareBuffer_CreateFromNativeHandle. eglCreateImageKHR then fails (EGL_BAD_ATTRIBUTE /
    # 12300) and the deferred hyperlapse path encodes empty green frames. Force
    # HAL_PIXEL_FORMAT_YCbCr_420_888 (0x23) at the four CreateFromNativeHandle call sites:
    # ldr w4,[xN,#0x2c] -> mov w4,#0x23 (52800464).
    'odm/lib64/libEIS.so': blob_fixup()
        .clear_symbol_version('AHardwareBuffer_acquire')
        .clear_symbol_version('AHardwareBuffer_allocate')
        .clear_symbol_version('AHardwareBuffer_describe')
        .clear_symbol_version('AHardwareBuffer_lock')
        .clear_symbol_version('AHardwareBuffer_lockPlanes')
        .clear_symbol_version('AHardwareBuffer_release')
        .clear_symbol_version('AHardwareBuffer_unlock')
        .binary_regex_replace(
            re.escape(b'\x84\x2e\x40\xb9\xe1\x8b\x44\x29\xe3\x2f\x40\xb9\x05\x40\x80\x52'),
            b'\x64\x04\x80\x52\xe1\x8b\x44\x29\xe3\x2f\x40\xb9\x05\x40\x80\x52',
        )
        .binary_regex_replace(
            re.escape(b'\x04\x2f\x40\xb9\x05\x20\x80\x52\x45\x00\xa0\x72\xe0\x03\x18\xaa'),
            b'\x64\x04\x80\x52\x05\x20\x80\x52\x45\x00\xa0\x72\xe0\x03\x18\xaa',
        )
        .binary_regex_replace(
            re.escape(b'\xff\x03\x00\xf9\x28\x10\x40\xf9\x04\x2c\x40\xb9\x01\x89\x40\x29\x86\xc2\xff\x97'),
            b'\xff\x03\x00\xf9\x28\x10\x40\xf9\x64\x04\x80\x52\x01\x89\x40\x29\x86\xc2\xff\x97',
        )
        .binary_regex_replace(
            re.escape(b'\xff\x03\x00\xf9\x28\x10\x40\xf9\x04\x2c\x40\xb9\x01\x89\x40\x29\x39\xc2\xff\x97'),
            b'\xff\x03\x00\xf9\x28\x10\x40\xf9\x64\x04\x80\x52\x01\x89\x40\x29\x39\xc2\xff\x97',
        ),
    # Master/Pro-mode photos come out with RED/BLUE swapped. Pro mode captures RAW10 and the
    # OnePlus OCCE tone-mapper (libBasicTonePhoto.so) runs an OpenGL shader whose body contains a
    # U/V (Cb/Cr) reorder `dstYuv = vec4(dstYuv.r, dstYuv.b, dstYuv.g, 1.0)`. On this port the net
    # result is a single uncompensated chroma swap -> R/B swapped JPEG. Undo the swap in the
    # embedded GLSL (length-preserving). Normal/Photo mode does NOT use BasicTone, so this only
    # affects the (otherwise crisp) Master/Pro path..
    'odm/lib64/libBasicTonePhoto.so': blob_fixup()
        .binary_regex_replace(
            b'vec4\\(dstYuv\\.r, dstYuv\\.b, dstYuv\\.g, 1\\.0\\)',
            b'vec4(dstYuv.r, dstYuv.g, dstYuv.b, 1.0)',
        ),
    'odm/lib64/libsensorbridge.so': blob_fixup()
        .replace_needed('android.hardware.sensors-V2-ndk.so', 'android.hardware.sensors-V3-ndk.so'),
    (
        'vendor/lib64/camera/components/com.qti.node.dewarp.so',
        'vendor/lib64/hw/com.qti.chi.override.so',
        'vendor/lib64/libcamximageformatutils.so',
        'vendor/lib64/libchifeature2.so',
    ): blob_fixup()
        .replace_needed('android.hardware.graphics.allocator-V1-ndk.so', 'android.hardware.graphics.allocator-V2-ndk.so'),
    'vendor/lib64/vendor.qti.hardware.camera.offlinecamera-service-impl.so': blob_fixup()
        .replace_needed('android.hardware.graphics.allocator-V1-ndk.so', 'android.hardware.graphics.allocator-V2-ndk.so')
        # convertAndImportBuffer reads the offline-metadata buffer size from the SnapHandle's
        # aligned_width_in_bytes field (handle+0x1c), but on this build that field holds a bogus
        # stride (e.g. 512) for the metadata BLOB while the real byte size is in the next field
        # (aligned_width_in_pixels, handle+0x20). That truncates the metadata copy to 512 bytes
        # and crashes CamX (MetaBuffer::AllocateBuffer). Patch the load to read +0x20 instead of
        # +0x1c:  ldr w27,[x21,#0x1c] (bb1e40b9) -> ldr w27,[x21,#0x20] (bb2240b9).
        # 12-byte anchor = ldr x21,[x12,#0x30]; ldr w27,[x21,#0x1c]; ldr w0,[x21,#0xc].
        .binary_regex_replace(
            re.escape(b'\x95\x19\x40\xf9\xbb\x1e\x40\xb9\xa0\x0e\x40\xb9'),
            b'\x95\x19\x40\xf9\xbb\x22\x40\xb9\xa0\x0e\x40\xb9',
        ),
    'odm/etc/camera/CameraHWConfiguration.config': blob_fixup()
        .regex_replace('enableSWfdForThirdCamUnit   = FALSE', 'enableSWfdForThirdCamUnit   = TRUE')
        .regex_replace('fdSupport                 = FALSE;', 'fdSupport                 = TRUE;'),
    'odm/etc/camera/config/oplus_camera_config': blob_fixup()
        .call(set_cross_window_blur_zero)
        .call(set_120fps_guide_support)
        .call(set_slowvideo_wide_120fps_not_support)
        .call(set_video_1080p_120fps_support)
        .call(set_video_1080p_120fps_zoom_range)
        .call(set_video_1080p120fps_max_zoom_list)
        .call(set_video_120fps_camera_main_only_support)
        .call(set_video_4k_120fps_support)
        .call(set_video_4k_120fps_zoom_range)
        .call(set_video_4k120fps_max_zoom_list)
        .call(set_video_dv_120fps_support)
        .call(set_super_text_not_support),
    'system_ext/lib64/libdolbyproxyandroid.so': blob_fixup()
        .add_needed('libshim_dolbyproxy.so'),
}  # fmt: skip

module = ExtractUtilsModule(
    'dodge',
    'oneplus',
    namespace_imports=namespace_imports,
    blob_fixups=blob_fixups,
    lib_fixups=lib_fixups,
    add_firmware_proprietary_file=True,
)

add_generated_thermal_engine_config(module)

if __name__ == '__main__':
    utils = ExtractUtils.device_with_common(
        module, 'sm8750-common', module.vendor
    )
    utils.run()
