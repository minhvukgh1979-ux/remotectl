# RemoteCtl – server nằm ngay trên điện thoại

Trình duyệt ⇄ (Tailscale) ⇄ App RemoteCtl trên điện thoại. Không cần PC làm server, không cần Termux.

## Phát hành và cập nhật
1. Repo GitHub để **public** (app cần đọc được Releases; đừng commit khóa hay mật khẩu).
2. Settings > Secrets > Actions: thêm `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD` (dùng lại khóa của hochub, alias `toanvanon`).
3. Mỗi lần sửa: ghi vài dòng vào `CHANGELOG.md`, đẩy lên `main`. APK nằm ở mục Releases.
4. Mở app sẽ thấy báo bản mới > Tải về > Cài đè. Cài xong phải bấm "Bắt đầu server" lại.

## Cài đặt
1. Cài APK. Android 13+ nếu Trợ năng bị mờ: Thông tin ứng dụng > ⋮ > Cho phép cài đặt bị hạn chế.
2. Mở app > "1. Bật Trợ năng" > bật RemoteCtl.
3. "2. Bắt đầu server" > chọn quay **toàn bộ màn hình**.
4. Mở địa chỉ `https://....trycloudflare.com` app hiện ra, nhập mật khẩu. Không cần cài thêm gì.

## Lưu ý
- Địa chỉ đổi mỗi lần bấm "Bắt đầu". Giữ mật khẩu vì địa chỉ này công khai trên internet.
- APK phải build bằng GitHub Actions (có kèm cloudflared, chỉ cho máy arm64).
- Cắm sạc, tắt tối ưu pin cho RemoteCtl, để màn hình không tự khóa.
- Sau khi khởi động lại (hoặc trên một số máy là sau khi khóa màn hình) phải bấm "Bắt đầu" lại trên điện thoại.
- "Điền chữ" ghi đè nội dung ô đang chọn; bấm nút gửi của Zalo trên hình để gửi.
- Không chạy được trên trang GitHub Pages; trang điều khiển do điện thoại tự phục vụ.
- Nên dùng máy phụ, không cài app ngân hàng.
