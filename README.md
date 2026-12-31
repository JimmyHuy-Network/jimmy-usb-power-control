# Jimmy USB Power Control

Pixel 7 Pro (cheetah), Android 17, Magisk. Chưa kiểm thử trên phần cứng.
Chỉ cài từ kho JimmyHuy-Network/jimmy-usb-power-control sau khi xác minh chủ sở hữu và bản phát hành công khai.

Tải Jimmy-USB-Power-Control-1.0.2.zip từ Releases, kiểm tra SHA256SUMS.
Bản 1.0.1 thiếu updateJson nên cần chọn Magisk → Modules → Install from storage
một lần, chọn ZIP rồi khởi động lại. Khi có bản mới với versionCode lớn hơn,
chọn Update trong Modules và khởi động lại. Không cần APK.

Action chuyển Normal → Block IN (hạn chế nhận điện) → Block OUT (hạn chế cấp điện)
→ Data Only (cả hai) → Normal. Kiểm tra trạng thái sạc thực tế. Khi cần sạc,
trở về Normal. Mặc định không tự áp dụng khi khởi động. Cài mới không ghi USB.
Nâng cấp giữ mode hợp lệ và chỉ giữ tự khôi phục nếu đã bật. Không sao chép khóa hoặc log.
Khi pin ≤15% hoặc không đọc được, bộ điều khiển bỏ qua khôi phục chế độ chặn nhận điện.

## Phát hành

Trên Linux chạy python3 build.py rồi python3 -m unittest discover -s tests -v.
Tăng version, versionCode trong module/module.prop, sửa thông báo customize.sh
và changelog.md trước mỗi bản mới. Đẩy main và tag v<version> riêng, ví dụ
git push origin main rồi git push origin v1.0.2. GitHub Actions cần quyền ghi contents.
Chỉ đánh dấu latest cho phiên bản cao hơn. Kiểm tra tải ẩn danh updateJson từ
module.prop, zipUrl và changelog trong JSON rồi chạy sha256sum -c SHA256SUMS
trong thư mục chứa bốn asset. Không cài bản thử nếu chưa kiểm soát địa chỉ cập nhật.
