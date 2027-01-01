undefined
### Quyền root

Mở ứng dụng và bấm **Yêu cầu quyền root**. Nếu trình quản lý root hiện hộp thoại, bạn có thể cấp quyền ở đó. Từ Magisk 31.1, quyền được cấp trước trong Magisk. Khi app báo thiếu quyền, bấm **Mở Magisk** nếu nút này hiện, rồi vào **Superuser → Thêm (+) → USB Power Control** và cấp quyền. Quay lại app và bấm kiểm tra lại quyền. Ứng dụng chỉ bật chế độ USB khi đã xác minh UID 0 và đọc được trạng thái driver. Nếu quyền bị từ chối hoặc yêu cầu hết thời gian, bạn có thể thử lại. Sau khi quay lại từ Cài đặt USB, bấm **Đọc lại trạng thái** để làm mới.

### Chiều cấp nguồn trong app

Khi chọn Block IN, app đề nghị vai trò Source. Khi chọn Block OUT, app đề nghị Sink. Sau xác nhận, app đọc lại vai trò trước khi gửi lệnh giới hạn tới module. Nếu Android chỉ hỗ trợ đổi cả dữ liệu trên kết nối USB-PD, app nêu rõ vai trò dữ liệu mới trước khi bạn xác nhận. Khi không xác minh được chiều nguồn, **Chỉ chặn nguồn** là lựa chọn riêng để áp dụng giới hạn module. Nút Action của Magisk vẫn chỉ chuyển chế độ giới hạn.
