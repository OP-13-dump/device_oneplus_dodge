# android16-6.12 kernel: prebuilt by default. The prebuilt is made by the
# inline build (device/oneplus/sm8750-kernel/extract.sh); clone the kernel
# sources only to rebuild it. With them present the ROM builds the kernel
# inline instead (SM8750_KERNEL_PREBUILT in BoardConfigCommon.mk).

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
        git clone -b android16-6.12 --depth=1 --recurse-submodules https://github.com/OP-13-dump/android_kernel_oneplus_sm8750 $SM8750_KP/kernel_platform/common
        git -C $SM8750_KP/kernel_platform/common submodule update --init KernelSU
        git clone -b android16-6.12 --depth=1 https://github.com/OP-13-dump/android_kernel_oneplus_sm8750-qcom $SM8750_KP/kernel_platform/soc-repo
        git clone -b android16-6.12 --depth=1 https://github.com/OP-13-dump/android_kernel_oneplus_sm8750-qcom-devicetree $SM8750_KP/kernel_platform/qcom/opensource/devicetree
        git clone -b android16-6.12 --depth=1 https://github.com/OP-13-dump/android_kernel_oneplus_sm8750-devicetrees $SM8750_KP/kernel_platform/sm8750-devicetrees
        git clone -b android16-6.12 https://github.com/OP-13-dump/android_kernel_oneplus_sm8750-modules $SM8750_KP/vendor/oplus/sm8750-modules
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
