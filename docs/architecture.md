# Kiến trúc và dữ liệu Song Social

## Luồng hệ thống

```text
Browser ── HTTPS ──> Next.js (apps/web, Vercel hoặc Docker)
                         │
                  /api/v1 proxy; BACKEND_URL (server only)
                         │
                         v
                     Spring Boot (apps/api) ── JDBC ──> PostgreSQL
Browser <======== WebSocket /ws/messages ========┘
Browser ── YouTube IFrame ──> bản thu gốc
```

HTTP thực hiện đăng nhập, kiểm tra quyền, gửi và lấy nội dung tin nhắn. Khi PostgreSQL đã lưu tin, API báo thay đổi qua WebSocket cho hai tài khoản tham gia; trình duyệt tải nội dung qua HTTP. WebSocket dùng vé có hạn dùng trong bộ nhớ của **một** API instance. Flyway tạo và cập nhật schema khi API khởi động. Ứng dụng ghi dữ liệu vào PostgreSQL, không ghi vào Git.

## Những gì có trong Git

| Nguồn | Nội dung |
| --- | --- |
| `apps/web/`, `apps/api/` | Mã Next.js và Spring Boot, Dockerfiles, kiểm thử |
| `docker-compose.yml`, `.env.example`, `.github/workflows/ci.yml` | Kết nối ba thành phần khi chạy local, cấu hình mẫu và kiểm thử tự động |
| [Migrations Flyway](../apps/api/src/main/resources/db/migration) | Cấu trúc bảng, khóa, ràng buộc, chỉ mục và lịch sử thay đổi schema dưới dạng SQL |
| `tools/catalog/` | Công cụ nhập dữ liệu lời đã duyệt và dữ liệu kiểm thử/mẫu. Không phải kho lời đã có quyền sử dụng |
| `DemoSeed.java` trong API | Một số bài hát/cộng đồng minh họa tùy cấu hình. Không phải dữ liệu của người dùng thật |

| Migration | Bảng và thay đổi |
| --- | --- |
| V1 | `accounts`, `music_tracks`, `lyric_passages`, `social_posts`, `follows`, `post_likes`, `saved_posts`, `comments`, `spring_session`, `spring_session_attributes` |
| V2 | Đính kèm nhạc vào `comments`; tạo `direct_messages` với người gửi/nhận, nội dung, bài/đoạn lời tùy chọn |
| V3 | `playlists` thuộc từng tài khoản; `playlist_tracks` giữ thứ tự phát |
| V4 | `direct_messages.client_message_id`; khóa duy nhất theo người gửi để chống gửi trùng |

Khóa ngoại liên kết mỗi bản ghi lời với một bản thu; bài đăng/trả lời có thể tham chiếu bản thu và đoạn lời. Tin nhắn và danh sách nhạc gắn với tài khoản. API kiểm tra quyền trước khi trả dữ liệu riêng tư, ngay cả khi có ID bản ghi. Bảng `flyway_schema_history` được Flyway tạo ở database đích để kiểm tra migration đã chạy.

**Git không thay cho backup dữ liệu.** Clone repo và chạy Flyway dựng lại được database trống (có thể kèm demo); không khôi phục các tài khoản, tin nhắn, playlist, bài đăng hay dữ liệu nhập thật. Với Docker Compose, các hàng PostgreSQL nằm trong volume `postgres_data`; cài đặt hosted có thể dùng storage riêng. Các cấu hình/secret của môi trường chạy và file lời có giấy phép phải lưu riêng. Web preview chỉ đọc vẫn chạy được dù chưa kết nối PostgreSQL.

- [Backup và phục hồi PostgreSQL](database-recovery.md)
- [Triển khai và kiểm thử](deployment.md)
