# Third-Party Notices

This project depends on third-party software and bundles third-party native libraries. This document summarizes the information verified during development. **Before redistributing binaries (APK/AAB), review the exact upstream license texts and obligations for the specific versions and binaries you ship.**

## Android/Java dependencies

### UVCAndroid
- **Package**: `com.herohan:UVCAndroid:1.0.13`
- **Source**: https://github.com/shiyinghan/UVCAndroid
- **License**: Apache License 2.0
- **License URL**: http://www.apache.org/licenses/LICENSE-2.0
- **Notes**: Maven metadata and GitHub repository indicate Apache-2.0.

### AndroidUSBCamera (ernestp fork)
- **Packages**: `com.github.ernestp.AndroidUSBCamera:libausbc:3.6.0`, `com.github.ernestp.AndroidUSBCamera:libuvc:3.6.0`
- **Source**: https://github.com/ernestp/AndroidUSBCamera
- **License**: Apache License 2.0
- **License URL**: http://www.apache.org/licenses/LICENSE-2.0
- **Notes**: Fork of `jiangdongguo/AndroidUSBCamera`. The repository LICENSE is Apache-2.0; its README includes copyright notices for Jiangdongguo and Ernest Poletaev/contributors.

## Bundled native libraries (`app/src/main/jniLibs/`)

The following `.so` files are included in the repository for ABI coverage and as part of the UVCAndroid/libuvc native conflict workaround:

- `libUVCCamera.so`
- `libuvc.so`
- `libusb1.0.so`
- `libjpeg-turbo212.so`
- `libyuv.so`

**Provenance (verified locally):** these files match the native libraries packaged in `com.herohan:UVCAndroid:1.0.13` AAR (same file names/sizes per ABI at the time of review). They were copied into `app/src/main/jniLibs/` to ensure the UVCAndroid-compatible native symbols are used at runtime.

**License review required:** the AARs inspected did not include LICENSE/NOTICE files for these native components. Before redistribution, confirm the exact license and compliance requirements for the specific binary provenance, including at minimum:

| Library | Common upstream license (verify) | Compliance notes |
|---|---|---|
| `libusb1.0.so` | LGPL-2.1-or-later (typical for libusb) | If LGPL applies, provide license text, copyright notices, and comply with dynamic-linking/relink requirements as applicable. |
| `libjpeg-turbo212.so` | IJG/BSD-3-Clause/zlib-style (libjpeg-turbo has a multi-license notice) | Include the applicable libjpeg-turbo license/notice texts. |
| `libyuv.so` | BSD-3-Clause (typical for libyuv) | Preserve copyright/license notice in redistribution. |
| `libuvc.so` | BSD-style / project-specific (verify upstream used by UVCAndroid) | Confirm exact upstream repository and license. |
| `libUVCCamera.so` | Project-specific; often derived from saki/UVCCamera lineage (verify) | Confirm exact upstream repository and license. |

## Project note

This repository currently contains a workaround for a native JNI symbol conflict between ernestp/libuvc 3.6.0 and UVCAndroid 1.0.13. See `app/build.gradle.kts` task `fixUvcNativeConflict` and the `jniLibs`/packaging configuration. If dependency versions change, re-audit bundled natives and licenses.
