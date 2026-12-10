#!/usr/bin/env python3
"""CI 专用：为 Kotlin 编译验证生成占位的 ffmpeg-kit AAR。

真正的 AAR 需要跑 tools/ffmpeg/build_ffmpeg_kit_wsl.sh 构建，成本高。
编译验证只需要 preBuild 的校验放过，不产出 APK，所以用占位包应付校验。
本脚本只在 CI 临时工作区运行，产物不进仓库。
"""

import sys
import zipfile

AAR_PATH = "app/libs/ffmpeg-kit-local.aar"

# 与 app/build.gradle.kts 中 requiredFfmpegKitArm64Libraries 保持一致
ENTRIES = [
    "jni/arm64-v8a/libc++_shared.so",
    "jni/arm64-v8a/libffmpegkit.so",
    "jni/arm64-v8a/libavcodec.so",
    "jni/arm64-v8a/libavdevice.so",
    "jni/arm64-v8a/libavfilter.so",
    "jni/arm64-v8a/libavformat.so",
    "jni/arm64-v8a/libavutil.so",
    "jni/arm64-v8a/libswresample.so",
    "jni/arm64-v8a/libswscale.so",
    "jni/arm64-v8a/libffmpegkit_abidetect.so",
]


def main() -> int:
    # AAR 必须带 AndroidManifest.xml，否则 AarResourcesCompilerTransform 会失败。
    manifest = (
        '<?xml version="1.0" encoding="utf-8"?>\n'
        '<manifest xmlns:android="http://schemas.android.com/apk/res/android"\n'
        '    package="com.arthenica.ffmpegkit.local">\n'
        '    <uses-sdk android:minSdkVersion="21" />\n'
        '</manifest>\n'
    )
    with zipfile.ZipFile(AAR_PATH, "w") as archive:
        archive.writestr("AndroidManifest.xml", manifest)
        archive.writestr("R.txt", "")
        archive.writestr("classes.jar", _empty_jar())
        for name in ENTRIES:
            archive.writestr(name, b"placeholder-for-compile-check")
    print(f"stub aar written: {AAR_PATH} ({len(ENTRIES)} native entries)")
    return 0


def _empty_jar() -> bytes:
    """构造一个空 classes.jar，满足 AAR 结构要求。"""
    import io

    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w") as jar:
        jar.writestr("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\n")
    return buffer.getvalue()


if __name__ == "__main__":
    sys.exit(main())