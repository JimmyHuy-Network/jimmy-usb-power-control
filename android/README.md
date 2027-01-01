# Jimmy USB Power Control cho Android

Ứng dụng đi kèm module Magisk Jimmy USB Power Control. Cài module và khởi động lại trước khi mở app. Magisk sẽ hỏi quyền Superuser khi ứng dụng đọc driver lần đầu.

Màn hình chính hiển thị chế độ đọc được từ driver. Bấm Normal, Block IN, Block OUT hoặc Data Only để chọn trực tiếp. Ứng dụng đọc lại driver sau mỗi lần gửi lệnh. Khi không xác minh được, màn hình hiện **Unknown** và khóa các nút chế độ. Bấm **Đọc lại trạng thái** để kiểm tra lại. Nút riêng đổi vai trò nguồn Source/Sink trên Pixel 7 Pro chạy Android 17 khi USBService báo có thể giữ nguyên vai trò dữ liệu. Ứng dụng hỏi xác nhận vì thao tác có thể gián đoạn USB tethering hoặc MTP. Khi USBService không trả trạng thái cổng, app chỉ đọc vai trò Type‑C từ kernel. Nếu chưa xác minh được tổ hợp, app mở Cài đặt Android để bạn chọn trong Thiết bị đã kết nối → USB.

Tile **USB Power** hiển thị trạng thái khi mở Cài đặt nhanh và mở app khi bấm.

## APK thử nghiệm

Mở mục Actions của pull request, chọn lượt chạy **Android companion** rồi tải artifact **Jimmy-USB-Power-Control-debug-…**. Artifact chứa APK và `SHA256SUMS`. Giải nén và chạy `sha256sum -c SHA256SUMS` để kiểm tra. APK được ký bằng debug key của runner. Android có thể yêu cầu gỡ bản app cũ nếu chữ ký khác.

Build trên máy dev với JDK 17, Gradle 8.9, Android SDK 35 và Build Tools 35.0.0.

```sh
cd android
gradle :app:testDebugUnitTest :app:assembleDebug
```

APK ở `app/build/outputs/apk/debug/app-debug.apk`. Package là `io.jimmy.usbpower` và cần Android 8.0 (API 26) trở lên. Khả năng điều khiển USB phụ thuộc module, driver và thiết bị.

## Cập nhật APK

Nút **Kiểm tra cập nhật APK** đọc kênh GitHub Releases `apk-vX.Y.Z`. App hỏi trước khi tải, rồi xác minh SHA-256, package, versionCode và chữ ký khớp bản đang cài. Trình cài đặt Android yêu cầu xác nhận. Để chuyển từ APK debug sang bản ký phát hành, có thể cần gỡ app debug một lần.

Chạy workflow **Prepare signed Android APK** sau khi được duyệt. Cấu hình môi trường GitHub Actions `android-apk-signing` với keystore phát hành được giữ riêng và các secret `ANDROID_APK_KEYSTORE_BASE64`, `ANDROID_APK_KEYSTORE_PASSWORD`, `ANDROID_APK_KEY_ALIAS`, `ANDROID_APK_KEY_PASSWORD`. Đặt biến `ANDROID_APK_SIGNER_SHA256` thành SHA-256 chứng chỉ đã duyệt. Dùng cùng chứng chỉ cho các bản cập nhật tiếp theo.

Workflow tạo artifact có APK ký phát hành, `apk-update.json` và `SHA256SUMS`. Sau khi kiểm duyệt, maintainer tạo release APK riêng với `make_latest=false` để URL cập nhật Magisk tiếp tục trỏ đến bản module. Ví dụ với bản APK 1.0.5 đã duyệt:

```sh
gh release create apk-v1.0.5 Jimmy-USB-Power-Control.apk apk-update.json SHA256SUMS --latest=false --target <commit-da-duyet>
```

### Thiết bị điều khiển USB

Host nghĩa là điện thoại này điều khiển USB, còn Device nghĩa là thiết bị ở đầu kia điều khiển. Nút đổi chỉ hoạt động khi Android xác nhận hỗ trợ tổ hợp giữ nguyên Source/Sink. App hỏi xác nhận rồi đọc lại vai trò. Nếu quyền đổi không xác minh được, mở Cài đặt Android → Thiết bị đã kết nối → USB.
