# Render miễn phí: Song Social thử nghiệm

Đây là cấu hình tùy chọn cho **một preview riêng**, không chỉnh project hoặc domain Vercel hiện tại, không dùng production DB và không tự nâng gói. Chỉ triển khai sau khi chủ workspace duyệt kết nối GitHub với Render và duyệt đúng hai tài nguyên Free. Dừng nếu workspace hết suất DB Free, tài nguyên không đúng hoặc dashboard yêu cầu gói trả phí. Với yêu cầu không phát sinh phí, chỉ dùng workspace được duyệt **không có phương thức thanh toán**: Render có thể tính phí băng thông/build vượt hạn mức nếu đã gắn thanh toán. Không thêm thẻ hay đổi gói để tiếp tục.

Theo [giới hạn Free của Render](https://render.com/docs/free), web service ngủ sau 15 phút không có truy cập và thường cần khoảng một phút để thức dậy; PostgreSQL Free có 1 GB, hết hạn sau 30 ngày và không có backup quản lý. Đây không phải hạ tầng lâu dài. Nếu cần giữ dữ liệu thử nghiệm, dùng [quy trình backup](database-recovery.md) trước khi hết hạn và trong phạm vi đã được duyệt.

## 1. Database trước, chưa có API công khai

1. Chọn nhánh preview đã qua CI, dùng Blueprint Path `deploy/render/preview-db.yaml` theo [hướng dẫn Render](https://render.com/docs/infrastructure-as-code). Xác nhận **chỉ một** PostgreSQL Free tại Singapore. Không kết nối production DB. Blueprint mặc định chặn truy cập DB từ bên ngoài.
2. Ghi nhận chính xác tên database và username trên dashboard; Render có thể thêm hậu tố. Dùng máy quản trị được phép, có Java 21 và kết nối PostgreSQL qua TLS. Nếu máy nằm bên ngoài private network của Render, chỉ mở tạm đúng IP egress của máy đó trong [DB Access Control](https://render.com/docs/postgresql-creating-connecting). Không dùng `0.0.0.0/0`; nếu không có IP egress tin cậy hoặc không xác minh được TLS, dừng.
3. Tạo bốn tài khoản từ bốn danh tính workspace đã xác minh. Đây là đăng nhập Song Social riêng, không tạo Google/ChatGPT SSO, không mời hay gửi mật khẩu tự động. Cần kênh an toàn để các editor chọn/nhận mật khẩu riêng. Không đưa thông tin cá nhân, mật khẩu hay hash vào Git, chat, email, PR, pipeline hay log. Email đăng nhập cần trùng với danh tính đã duyệt; chọn tên và handle công khai với từng editor.
4. Build jar của commit đã duyệt và chạy trong terminal riêng:

   ```sh
   mvn -B -f apps/api/pom.xml package
   python scripts/provision-preview-editors.py --empty-preview-db \
     --db-host '<external Render database hostname>' \
     --db-name '<song_social_preview or assigned suffix>' \
     --db-user '<preview database username>'
   ```

   Chương trình hỏi thông tin qua đầu vào ẩn, kiểm tra đúng bốn tài khoản, và chỉ kết nối PostgreSQL bên ngoài với `sslmode=verify-full`. Nó chạy jar trên `127.0.0.1` với cổng ngẫu nhiên, áp dụng migrations và kiểm tra database trống trước khi tạo tài khoản. Không forward hoặc tunnel cổng này; **không chạy API chế độ open trên Render**. Mỗi phiên setup đăng xuất; Java dừng trước khi in một dòng `SONG_PREVIEW_EDITOR_IDS`. Nếu có tài khoản tạo chưa hoàn chỉnh, script không in danh sách; kiểm tra riêng và xuất phát lại từ một DB thử nghiệm trống, không tiếp tục deploy.
5. Khôi phục DB Access Control về không có IP bên ngoài. Kiểm tra từ dashboard; không để rule tạm mở. Vercel không kết nối trực tiếp PostgreSQL.

## 2. API riêng chỉ chạy chế độ giới hạn

Dùng Blueprint Path `deploy/render/preview-api.yaml` trong **cùng workspace và vùng**. Quản lý trên nhánh đã duyệt, không bật auto-deploy. Blueprint tham chiếu DB đã tạo, không tạo DB mới. Xác nhận plan Free và đúng Dockerfile ở `apps/api`. Nhập biến trong dashboard, không lưu vào file:

| Biến | Giá trị |
| --- | --- |
| `SONG_PREVIEW_EDITOR_IDS` | Bốn UUID từ bước bootstrap; không thay bằng email hay UUID phỏng đoán. |
| `DATABASE_URL` | JDBC URL dùng **hostname nội bộ**: `jdbc:postgresql://<internal-host>:5432/<actual-db-name>`. Không chèn password vào URL. Username/password có liên kết riêng từ DB. |
| `CHAT_WEBSOCKET_URL` | `wss://<preview-api-host>/ws/messages`. Đặt thủ công sau deploy đầu và sau khi xác nhận đúng domain API. Ban đầu chat đồng bộ qua HTTP. |
| `CHAT_WEBSOCKET_ORIGINS` | Origin HTTPS cụ thể của **bản Vercel preview**, không gồm path/query. Không dùng wildcard. Đặt thủ công cùng lúc với URL trước khi bật WSS. |

API bị buộc ở `restricted-preview`: ID thiếu, sai, trùng hoặc không có trong DB khiến API không ready. Chỉ nối frontend sau khi `GET /api/v1/status` báo `status: "ok"` và `registrationOpen: false`. Không đổi sang open để xử lý lỗi. Preview có seed demo để thử bảng tin và gắn bài hát; tài khoản demo không đăng nhập được. Không tự nhập lời hát thật.

## 3. Web preview riêng

Đặt `BACKEND_URL` **chỉ cho bản Vercel preview riêng** trên đúng nhánh và đúng commit. Giá trị là HTTPS URL của API, không phải DB URL. Blueprint đã bật secure cookies. Không sửa production variables, domain production hoặc bản preview đọc cũ.

Kiểm tra bằng URL preview: cửa sổ ẩn danh đọc được bảng tin, không có đăng ký mới, tài khoản ngoài danh sách không đăng nhập hay lấy vé WebSocket được, editor đăng và sửa dữ liệu của mình, tin nhắn vẫn riêng tư. Sau khi đổi URL preview, cập nhật origin WebSocket. Cold start có thể khiến web tạm thời hiện chế độ chỉ đọc; đợi API thức rồi thử lại. Nếu không cần test nữa, tắt preview web/API trước, chỉ dọn DB sau khi đã xác nhận retention/backup.
