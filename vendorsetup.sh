# Clone Devices specific repos
git clone -b 16.2-6.12 https://github.com/OP-13-dump/device_oneplus_sm8750-common device/oneplus/sm8750-common

# android16-6.12 kernel: prebuilt by default. The prebuilt is made by the
# inline build (device/oneplus/sm8750-kernel/extract.sh); clone the kernel
# sources only to rebuild it. With them present the ROM builds the kernel
# inline instead (SM8750_KERNEL_PREBUILT in BoardConfigCommon.mk).
git clone -b 16.2-6.12 --depth=1 https://github.com/OP-13-dump/android_device_oneplus_sm8750-kernel device/oneplus/sm8750-kernel

echo ""
if [ -c /dev/tty ]; then
    read -p "Clone kernel sources for an inline kernel build? (y/n) [default: n]: " kernel_choice < /dev/tty
else
    read -p "Clone kernel sources for an inline kernel build? (y/n) [default: n]: " kernel_choice
fi

case "$kernel_choice" in
    [yY]*|1)
        # Same layout as kernel_build_script 6.12 (kp612.xml), so the relative
        # paths between the trees match the Kleaf build.
        SM8750_KP=kernel/oneplus/sm8750-612
        # KernelSU/ is the ReSukiSU submodule. Its Kbuild takes the version from the
        # commit count, so the submodule is cloned with full history.
        git clone -b 16.2 --depth=1 --recurse-submodules https://github.com/OP-13-dump/android_kernel_oneplus_sm8750-612 $SM8750_KP/kernel_platform/common
        git -C $SM8750_KP/kernel_platform/common submodule update --init KernelSU
        git clone -b 16.2 --depth=1 https://github.com/OP-13-dump/android_kernel_oneplus_sm8750-qcom-612 $SM8750_KP/kernel_platform/soc-repo
        git clone -b 16.2 --depth=1 https://github.com/OP-13-dump/android_kernel_oneplus_sm8750-qcom-devicetree-612 $SM8750_KP/kernel_platform/qcom/opensource/devicetree
        git clone -b 16.2 --depth=1 https://github.com/OP-13-dump/android_kernel_oneplus_sm8750-devicetrees-612 $SM8750_KP/kernel_platform/sm8750-devicetrees
        git clone -b 16.2 https://github.com/OP-13-dump/android_kernel_oneplus_sm8750-modules-612 $SM8750_KP/vendor/oplus/sm8750-modules
        ln -sfn ../vendor/oplus/sm8750-modules $SM8750_KP/kernel_platform/sm8750-modules
        # The kp612.xml linkfiles: module trace headers and Kbuild files reach the
        # techpacks through kernel_platform/vendor/{oplus,qcom,nxp}.
        ln -sfn ../vendor $SM8750_KP/kernel_platform/vendor
        for d in hardware kernel secure sensor; do
            ln -sfn sm8750-modules/oplus/$d $SM8750_KP/vendor/oplus/$d
        done
        mkdir -p $SM8750_KP/vendor/qcom/opensource $SM8750_KP/vendor/nxp/opensource
        for d in $SM8750_KP/vendor/oplus/sm8750-modules/qcom/opensource/*/; do
            d=$(basename $d)
            ln -sfn ../../oplus/sm8750-modules/qcom/opensource/$d $SM8750_KP/vendor/qcom/opensource/$d
        done
        ln -sfn ../../oplus/sm8750-modules/nxp/opensource/driver $SM8750_KP/vendor/nxp/opensource/driver
        # kernel.mk builds these trees; keep Soong out of their Android.bp files, which
        # duplicate the hardware/qcom-caf/common and vendor/lineage header modules.
        touch $SM8750_KP/.find-ignore
        ;;
    *)
        if [ -e kernel/oneplus/sm8750-612/kernel_platform/common/Makefile ]; then
            echo "kernel/oneplus/sm8750-612 is present: the kernel is still built inline."
            echo "Remove it, or set SM8750_KERNEL_PREBUILT=true, to use the prebuilt."
        else
            echo "Using the prebuilt kernel."
        fi
        ;;
esac

git clone -b 16.2 https://github.com/OP-13-dump/patches.git patches

# Sign keys
git clone -b 16.2 https://github.com/Lunaris-AOSP/vendor_lunaris-priv_keys.git vendor/lunaris-priv/keys

# Forked Audio & Diplay hals
rm -rf hardware/qcom-caf/sm8750/audio/primary-hal ; git clone https://github.com/OP-13-dump/android_hardware_qcom_audio-ar.git -b lineage-23.2-caf-sm8750 hardware/qcom-caf/sm8750/audio/primary-hal
rm -rf hardware/qcom-caf/sm8750/display/core ; git clone https://github.com/OP-13-dump/android_vendor_qcom_opensource_display-core.git -b lineage-23.2-caf-sm8750 hardware/qcom-caf/sm8750/display/core
rm -rf hardware/qcom-caf/sm8750/display/hal ; git clone https://github.com/OP-13-dump/android_hardware_qcom_display hardware/qcom-caf/sm8750/display/hal

echo ""
if [ -c /dev/tty ]; then
    read -p "Building for dodge?: (y/n) [default: n]: " choice < /dev/tty
else
    read -p "Building for dodge?: (y/n) [default: n]: " choice
fi

case "$choice" in
    [yY]*|1)
        echo "Removing existing Dolby,hardware/oplus and vendor/oplus/camera..."
        rm -rf hardware/oplus vendor/oplus/camera hardware/dolby vendor/oneplus/ packages/apps/LunarisDolby
        echo "Cloning dodge repos for Dolby,hardware/oplus, vendor/oplus/camera, vendor/oneplus/*..."
	git clone -b 16.2 https://gitlab.com/NoCache-69/proprietary_vendor_oneplus_dodge.git vendor/oneplus/dodge
	git clone -b 16.2 https://github.com/OP-13-dump/vendor_oneplus_sm8750-common vendor/oneplus/sm8750-common
	git clone -b 16.2 https://github.com/OP-13-dump/vendor_oneplus_ir vendor/oneplus/ir
        git clone -b 16.2 https://github.com/OP-13-dump/hardware_oplus hardware/oplus
	git clone -b 16.2 https://github.com/OP-13-dump/hardware_dolby hardware/dolby
        git clone -b 16.2 https://github.com/OP-13-dump/vendor_oplus_camera.git vendor/oplus/camera
        git clone -b 16.2 https://gitlab.com/NoCache-69/vendor_oplus_camera.git vendor/oplus/camera/camera
        ;;
    *)
        echo "Skipping dodge hardware/oplus & vendor/ repos."
        ;;
esac

echo ""
if [ -c /dev/tty ]; then
    read -p "Apply source-side patches? (y/n) [default: y]: " patch_choice < /dev/tty
else
    read -p "Apply source-side patches? (y/n) [default: y]: " patch_choice
fi

case "$patch_choice" in
    [yY]*|"")
        PATCH_SCRIPT="patches/apply.sh"
        if [ ! -f "$PATCH_SCRIPT" ]; then
            TOP_DIR="$(cd "$(dirname "${BASH_SOURCE[0]:-$0}")/../../.." && pwd)"
            PATCH_SCRIPT="$TOP_DIR/patches/apply.sh"
        fi

        if [ -f "$PATCH_SCRIPT" ]; then
            echo "Applying source-side patches..."
            bash "$PATCH_SCRIPT"
        else
            echo "patches/apply.sh not found!"
        fi
        ;;
    *)
        echo "Skipping source-side patches."
        ;;
esac
