# Jimmy USB Power Control

Module Magisk cho Pixel 7 Pro (cheetah), Android 17 và driver MAX77759.
Bản 1.0.3 đang thử nghiệm bằng mô phỏng. Chưa thử trên điện thoại.

## Dùng và xem trạng thái

Sau khi khởi động lại, cắm cáp rồi mở **Magisk → Modules**. Đọc dòng
**USB** của module. Nếu Magisk đang lưu giao diện cũ, mở lại trang Modules.
**Action** chuyển sang chế độ kế tiếp và in kết quả đọc từ driver.

| Chế độ | Giới hạn nhận điện | Giới hạn cấp điện |
| --- | --- | --- |
| Normal | Tắt | Tắt |
| Block IN | Bật | Tắt |
| Block OUT | Tắt | Bật |
| Data Only | Bật | Bật |

Thứ tự chuyển theo bảng rồi trở lại Normal. **Unknown** nghĩa là chưa đọc được
driver. **Android changed** cho biết đang có giới hạn dòng tùy chỉnh. Nếu có
giới hạn bên ngoài, Action có thể từ chối thay đổi. Muốn xem mà không chuyển
chế độ, chạy lệnh sau trong shell root.

```sh
sh /data/adb/modules/jimmy_usb_power_control/control.sh status
```

`MODE` là trạng thái driver. `SAVED_MODE` cho biết giới hạn của phiên hiện tại
mà module còn theo dõi. Nếu gỡ giới hạn chưa hoàn tất, `SAVED_MODE` về Normal
và module thử gỡ phần còn lại. Kiểm tra `MODE` và dòng điện thực trước khi
dựa vào khả năng sạc. Giá trị cờ USB-PD không đo dòng điện hay điện áp VBUS.

## Khi rút cáp hoặc đổi cài đặt Android

- Bộ theo dõi đọc trạng thái mỗi 2 giây khi hệ thống đang chạy. Khi thiết bị
  `port0-partner` biến mất hoặc đổi định danh, module gỡ giới hạn do mình đặt.
  Cắm lại hoặc khởi động lại cần dùng Action nếu muốn chặn điện. Cấu hình
  tự khôi phục cũ của 1.0.2 hết hiệu lực khi nâng cấp.
- Khi pin ≤15% hoặc không đọc được pin, module từ chối bật Block IN và
  Data Only, đồng thời gỡ giới hạn của phiên đang chặn nhận điện.
- Thay đổi vai trò có thể giữ nguyên partner hoặc khiến hệ thống tạo lại nó.
  Trường hợp thứ hai được xử lý như rút cáp. Khi máy ngủ hoặc cắm lại cực nhanh,
  thao tác gỡ có thể trễ. Nếu kernel tái sử dụng cùng định danh giữa hai lần
  đọc, module có thể bỏ lỡ sự kiện. Kiểm tra trạng thái sau khi cắm lại.
- Android chọn vai trò và chức năng USB. “Sạc thiết bị được kết nối” có thể
  vẫn bật trong Block OUT hoặc Data Only. Phụ kiện cần nguồn có thể mất kết nối.
  Khi Android đổi cờ, module đọc lại và không tự bật lại cờ đã tắt. Các tác nhân
  dùng chung cờ có thể ghi cùng giá trị nên không thể luôn xác định người ghi.
- Action áp dụng trực tiếp. Reset gadget sẽ ngắt kết nối dữ liệu, có thể làm
  rớt tethering, MTP hoặc webcam. Nếu thiết bị đàm phán sai, dừng truyền dữ
  liệu trước khi thử rút và cắm lại. Kiểm tra Normal trước khi chọn lại mode.

## Cài và kiểm tra cập nhật

Tải ZIP module từ [Releases](https://github.com/JimmyHuy-Network/jimmy-usb-power-control/releases/latest)
và đối chiếu SHA256SUMS. Từ 1.0.1, chọn **Install from storage** một lần
với ZIP từ 1.0.2 trở lên rồi khởi động lại. Không cần cài APK.

Từ 1.0.2, kết nối mạng và mở **Magisk → Modules**. Magisk đọc
[update.json](https://github.com/JimmyHuy-Network/jimmy-usb-power-control/releases/latest/download/update.json)
từ `updateJson` trong module.prop. Khi `versionCode` công khai lớn hơn số đang cài
(ví dụ 103 > 102), chọn **Update**, xem thay đổi, cài đặt và khởi động lại.
Nếu chưa thấy Update, mở lại Magisk và kiểm tra JSON. Bản nháp PR chưa xuất
hiện trên kênh này. Bản thử 103 sẽ chỉ thấy bản mới có mã lớn hơn 103.
Bộ theo dõi USB hoạt động ngoại tuyến. [Đặc tả Magisk](https://topjohnwu.github.io/Magisk/guides.html)

## Cơ chế và giới hạn

- [UsbService Android 17](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android17-release/services/usb/java/com/android/server/usb/UsbService.java)
  cung cấp lệnh chẩn đoán `dumpsys usb limit-power-transfer port0 true|false`.
  Module dùng lệnh này cho cả hai chiều rồi kiểm tra cờ vì kết quả dịch vụ
  được ghi vào log. Nếu bật Data Only thất bại, module báo lỗi và dọn giới hạn.
- [HAL GS201 nhánh main](https://android.googlesource.com/device/google/gs201/+/refs/heads/main/usb/usb/Usb.cpp)
  đặt hai cờ chung nhưng báo trạng thái qua cờ nhận điện.
  [UsbPortManager](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android17-release/services/usb/java/com/android/server/usb/UsbPortManager.java)
  có thể gỡ giới hạn khi ngắt kết nối. Block OUT có thể bị bỏ sót.
  Module dùng sysfs cho một chiều và gỡ cờ còn sót khi reset. Cần kiểm tra
  quyền SELinux, flock, stat, cổng và phiên bản HAL trên máy đích.
- [UsbBackend](https://android.googlesource.com/platform/packages/apps/Settings/+/refs/heads/android17-release/src/com/android/settings/connecteddevice/usb/UsbBackend.java)
  có thể ghép vai trò nguồn và dữ liệu tùy khả năng của cổng.
  [UsbGadget GS201](https://android.googlesource.com/device/google/gs201/+/refs/heads/main/usb/gadget/UsbGadget.cpp)
  tháo rồi gắn lại gadget khi reset. Module để Android quản lý những chức năng này.

## Kiểm tra và phát hành

```sh
python3 build.py
python3 -m unittest discover -s tests -v
(cd dist && sha256sum -c SHA256SUMS)
```

Trên Pixel cần thử Action với cáp đang kết nối, theo dõi tethering từ máy khách,
kiểm tra vai trò USB, công tắc sạc, dòng hai chiều, trạng thái sau rút/cắm nhanh,
khởi động lại và gỡ module. Dừng thử và khởi động lại nếu gỡ giới hạn thất bại.

Khi phát hành, tăng version và versionCode, cập nhật customize.sh và changelog.md.
Sau khi duyệt và hợp nhất, đẩy tag v<version> của commit đã duyệt để chạy workflow
Release. Kiểm tra bốn asset và tải ẩn danh cả JSON, ZIP, changelog bằng HTTPS.
