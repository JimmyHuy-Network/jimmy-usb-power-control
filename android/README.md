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
