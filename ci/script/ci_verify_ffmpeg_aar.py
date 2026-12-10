#!/usr/bin/env python3
"""校验下载到的 ffmpeg-kit AAR 是否完整。

CI 里打包前必须确认这个 AAR 带齐了原生库和 classes.jar，
否则 app:compileDebugKotlin 会因为找不到 FFmpegKit 类而失败。
"""

import sys
import zipfile

AAR_PATH = "app/libs/ffmpeg-kit-local.aar"

REQUIRED_ENTRIES = [
    "classes.jar",
    "jni/arm64-v8a/libc++_shared.so",
    "jni/arm64-v8a/libffmpegkit.so",
    "jni/arm64-v8a/libffmpegkit_abidetect.so",
    "jni/arm64-v8a/libavcodec.so",
    "jni/arm64-v8a/libavdevice.so",
    "jni/arm64-v8a/libavfilter.so",
    "jni/arm64-v8a/libavformat.so",
    "jni/arm64-v8a/libavutil.so",
    "jni/arm64-v8a/libswresample.so",
    "jni/arm64-v8a/libswscale.so",
]


def main() -> int:
    try:
        archive = zipfile.ZipFile(AAR_PATH)
    except (FileNotFoundError, zipfile.BadZipFile) as error:
        print(f"cannot open {AAR_PATH}: {error}", file=sys.stderr)
        return 1

    with archive as z:
        names = set(z.namelist())
        missing = [entry for entry in REQUIRED_ENTRIES if entry not in names]
        if missing:
            print(f"AAR missing entries: {missing}", file=sys.stderr)
            return 1

        empty = [
            entry
            for entry in REQUIRED_ENTRIES
            if entry.endswith(".so") and z.getinfo(entry).file_size == 0
        ]
        if empty:
            print(f"AAR has empty native libs: {empty}", file=sys.stderr)
            return 1

    print(f"ffmpeg-kit AAR verified: {len(REQUIRED_ENTRIES)} required entries present")
    return 0


if __name__ == "__main__":
    sys.exit(main())