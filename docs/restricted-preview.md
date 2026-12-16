# Bản thử nghiệm công khai, bốn tài khoản được ghi

Đây là quyền trong **Song Social**, không phải vai trò quản trị hay quyền triển khai của Vercel, ChatGPT workspace hay GitHub. Ai có link đều xem được bảng tin, hồ sơ công khai, tìm nhạc và bình luận đã đăng. Chỉ bốn tài khoản Song Social được cấp trước mới đăng nhập và thay đổi dữ liệu. Tin nhắn và thư viện cá nhân vẫn không công khai; tài khoản được cấp quyền cũng không sửa hoặc xóa bài của người khác.

## Chuẩn bị tài khoản và triển khai

1. Tạo **PostgreSQL riêng cho preview**, không dùng database thật, bản sao chứa dữ liệu thật, hoặc credentials production. Để nội dung sạch, dùng `SEED_DEMO=false`; nếu cần demo, chỉ bật nội dung có thể công khai.
2. Khởi động bản Java dự kiến triển khai trên **loopback hoặc mạng quản trị riêng, chưa để public**, với `SONG_ACCESS_MODE=open` và chưa có `SONG_PREVIEW_EDITOR_IDS`. Xác minh danh tính bốn người được phép theo danh sách workspace đã duyệt. Tạo đúng bốn tài khoản Song Social qua đăng ký trong luồng setup kín. Mỗi người nhập mật khẩu riêng qua kênh được duyệt; không đặt mật khẩu chung, lưu mật khẩu trong Git hoặc gửi mật khẩu qua log/chat. Ứng dụng hiện dùng đăng nhập Song Social, không tự đồng bộ SSO/thành viên workspace.
3. Lấy bốn UUID từ `id` trong kết quả đăng ký, hoặc từ `GET /api/v1/auth/me` của chính bốn phiên setup. Chọn theo UUID đã xác minh, không theo tên hiển thị, địa chỉ tự khai hoặc tài khoản demo. Đóng API setup và bật API preview với:
   - `SONG_ACCESS_MODE=restricted-preview`
   - `SONG_PREVIEW_EDITOR_IDS`: đúng bốn UUID khác nhau, phân cách bằng dấu phẩy, chỉ đặt phía Java API.
   - `SESSION_COOKIE_SECURE=true` khi mở qua HTTPS; chuẩn bị `CHAT_WEBSOCKET_URL` dạng `wss://` và `CHAT_WEBSOCKET_ORIGINS` là đúng origin của preview. Dùng một Java instance cho chat.
4. API không sẵn sàng nếu danh sách sai, trùng hoặc tham chiếu tài khoản chưa tồn tại, bị tắt hay là demo. Đợi `GET /api/v1/status` báo `status: "ok"` và `registrationOpen: false` **trước khi** mở public. Không công khai API chạy `open`. Sau đó đặt `BACKEND_URL` phía server của bản web preview riêng rồi kiểm tra lại status qua URL web.
5. Kiểm tra cửa sổ ẩn danh đọc được dữ liệu công khai. Với cookie và CSRF hợp lệ, thử rằng đăng ký mới, đăng nhập ngoài danh sách, tạo bài, chỉnh hồ sơ và xin vé WebSocket từ người ngoài đều thất bại; tin nhắn/playlist không hiện ở phiên khác. Kiểm tra mỗi editor đăng nhập và lưu được nội dung thử nghiệm. Không dùng kịch bản tạo dữ liệu test trên preview public nếu chưa có chấp thuận cho dữ liệu đó.

Quyền ghi được kiểm tra trong Java, không phụ thuộc việc ẩn nút trên web hay cơ chế bảo vệ URL ở Vercel. Phiên đăng nhập cũ của người không còn trong danh sách được xem là ẩn danh. Khi thay danh sách, phải cập nhật đủ bốn UUID đã duyệt và khởi động lại API. Tắt public ingress nếu cần dừng gấp; nếu muốn chuyển preview thành chỉ đọc trong khi giữ URL, gỡ `BACKEND_URL` cho bản web dự phòng và ngắt API preview. Không bao giờ đổi API preview sang `open` khi có public ingress còn hoạt động.

Nếu đã duyệt dùng Render, xem [hướng dẫn preview trên gói Free](render-preview.md) để dựng database riêng trước khi mở API.

## Diễn tập

```sh
mvn -B -f apps/api/pom.xml verify
# PostgreSQL dev/CI trên loopback, quyền CREATEDB. Cấp PGPASSWORD qua môi trường nếu cần.
python scripts/smoke-db-recovery.py --disposable-server --user song_social
```

Kịch bản tạo database test ngẫu nhiên và năm tài khoản tổng hợp. Nó chạy API setup cô lập, khởi động lại ở chế độ giới hạn rồi kiểm tra cả bốn editor và phiên ngoài danh sách đã có cookie. Không cấp quyền thật, không chạm dữ liệu thật.
