# Jimmy USB Power Control

Module Magisk cho Pixel 7 Pro (cheetah), Android 17 và driver MAX77759.
Bản 1.0.5 đang thử nghiệm bằng mô phỏng. Chưa xác minh bản này trên điện thoại.

## Dùng và xem trạng thái

Sau khi khởi động lại, cắm cáp rồi mở **Magisk → Modules**. **Action** chuyển
sang chế độ kế tiếp. Xem **Before**, **Requested** và **After** ngay trong
cửa sổ Action để đối chiếu yêu cầu với kết quả thực tế đọc từ driver.

Dòng **USB snapshot** là trạng thái lúc Magisk nạp thẻ. Nếu thẻ còn hiện
trạng thái cũ, mở lại mục Modules hoặc đóng rồi mở lại ứng dụng. Muốn xem
ngay mà không đổi chế độ, dùng lệnh chỉ đọc bên dưới.
[Magisk LocalModule](https://github.com/topjohnwu/Magisk/blob/ae07276d00527804f5eef4d5532e1778a1dd84dc/app/core/src/main/java/com/topjohnwu/magisk/core/model/module/LocalModule.kt#L88-L91)
đọc module.prop khi tạo đối tượng cho danh sách.

| Chế độ | Giới hạn nhận điện | Giới hạn cấp điện |
| --- | --- | --- |
| Normal | Tắt | Tắt |
| Block IN | Bật | Tắt |
| Block OUT | Tắt | Bật |
| Data Only | Bật | Bật |

Thứ tự chuyển theo bảng rồi trở lại Normal. **Unknown** nghĩa là chưa đọc được
driver. **Android changed** cho biết đang có giới hạn dòng tùy chỉnh. Nếu có
giới hạn bên ngoài, Action có thể từ chối thay đổi. Để đối chiếu driver và mô tả
đã lưu, chạy hai lệnh sau trong shell root.

```sh
sh /data/adb/modules/jimmy_usb_power_control/control.sh status
grep "^description=" /data/adb/modules/jimmy_usb_power_control/module.prop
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
(ví dụ 105 > 104), chọn **Update**, xem thay đổi, cài đặt và khởi động lại.
Nếu chưa thấy Update, mở lại Magisk và kiểm tra JSON. Bản nháp PR chưa xuất
hiện trên kênh này. Bản thử 105 sẽ chỉ thấy bản mới có mã lớn hơn 105.
Bộ theo dõi USB hoạt động ngoại tuyến. [Đặc tả Magisk](https://topjohnwu.github.io/Magisk/guides.html)

## Cơ chế và giới hạn

- [UsbService Android 17](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android17-release/services/usb/java/com/android/server/usb/UsbService.java)
  cung cấp lệnh chẩn đoán `dumpsys usb limit-power-transfer port0 true|false`.
  Khi chọn Data Only, module kiểm tra cờ trong khoảng một giây sau lệnh.
  Nếu vẫn ở chế độ ban đầu, module thử đặt các cờ còn thiếu một lần rồi đọc
  lại. Khi thấy một cờ bị gỡ, thay đổi dòng ngoài dự kiến, áp dụng dở dang,
  mất kết nối hoặc pin thấp, module dừng yêu cầu. Nếu Block OUT vẫn nguyên
  khi không thể thêm giới hạn nhận điện, module giữ Block OUT. Muốn trở về
  Normal khi gặp lỗi này, rút cáp rồi kiểm tra lại bằng status.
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

## Khóa trên Android

Từ 1.0.5, shell giữ tệp khóa mở và truyền bản sao cho `flock` qua đầu vào
chuẩn. Cách này dùng được khi mksh đóng các số mô tả tệp riêng lúc chạy lệnh
ngoài. Lệnh `set`, Action và tác vụ dọn phiên dùng chung một khóa. Bộ theo
dõi có khóa riêng để chỉ một tiến trình hoạt động. Nếu lấy khóa lỗi, lệnh
dừng trước khi ghi USB. Lệnh `status` vẫn đọc được trạng thái.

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
Sau khi hợp nhất vào main, workflow Release tạo bản phát hành nếu tag chưa tồn tại
và versionCode cao hơn bản hiện hành. Kiểm tra bốn asset và tải ẩn danh cả
JSON, ZIP, changelog bằng HTTPS.
